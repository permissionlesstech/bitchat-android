#!/usr/bin/env python3
"""ADB-driven mesh test orchestrator for two (or more) live devices.

Drives the debug-only TestHookReceiver in the app
(intent action: com.bitchat.droid.TEST_HOOK) to perform mesh operations:
peer scanning, connect, Noise handshake, DMs, file transfer, broadcast,
announce, and raw packet injection.

Each on-device command writes a JSON result to
cache/testhook/results/<id>.json inside the app sandbox; this module polls
for it via `run-as` and returns the parsed dict.

Typical usage:
    python3 tools/release_gate/mesh_lab.py setup --serial-a X --serial-b Y --apk app/build/outputs/apk/debug/app-debug.apk
    python3 tools/release_gate/mesh_lab.py scenario dm --serial-a X --serial-b Y
    python3 tools/release_gate/mesh_lab.py scenario all --serial-a X --serial-b Y
    python3 tools/release_gate/mesh_lab.py cmd --serial X scan --extra timeout_ms=30000
"""

from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import json
import random
import shlex
import string
import subprocess
import sys
import tempfile
import time
import uuid
from pathlib import Path

REPOSITORY_ROOT = Path(__file__).resolve().parents[2]
if str(REPOSITORY_ROOT) not in sys.path:
    sys.path.insert(0, str(REPOSITORY_ROOT))

from tools.release_gate.android_lab import APPLICATION_ID, find_adb, run_adb

TEST_HOOK_ACTION = "com.bitchat.droid.TEST_HOOK"
TEST_HOOK_COMPONENT = f"{APPLICATION_ID}/com.bitchat.android.testhook.TestHookReceiver"
RESULTS_DIR = "cache/testhook/results"
DEVICE_TMP_DIR = "/data/local/tmp/meshlab"
APP_FIXTURE_DIR = f"/data/data/{APPLICATION_ID}/cache/fixtures"

# The watch ships under the phone's application ID (one Play listing); its classes keep
# the com.bitchat.watch namespace.
WATCH_APPLICATION_ID = APPLICATION_ID
WATCH_TEST_HOOK_ACTION = "com.bitchat.watch.TEST_HOOK"
WATCH_TEST_HOOK_COMPONENT = f"{WATCH_APPLICATION_ID}/com.bitchat.watch.testhook.WearTestHookReceiver"

PERMISSIONS = [
    "android.permission.BLUETOOTH_SCAN",
    "android.permission.BLUETOOTH_CONNECT",
    "android.permission.BLUETOOTH_ADVERTISE",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.NEARBY_WIFI_DEVICES",
    "android.permission.RECORD_AUDIO",
]

WATCH_PERMISSIONS = [
    "android.permission.BLUETOOTH_SCAN",
    "android.permission.BLUETOOTH_CONNECT",
    "android.permission.BLUETOOTH_ADVERTISE",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.RECORD_AUDIO",
]


class MeshLabError(Exception):
    pass


def _shell(serial: str, command: str) -> str:
    return run_adb(serial, ["shell", command])


class Device:
    """One ADB-connected device running a debug build with the test hook."""

    def __init__(
        self,
        serial: str,
        alias: str,
        package: str = APPLICATION_ID,
        hook_action: str = TEST_HOOK_ACTION,
        hook_component: str = TEST_HOOK_COMPONENT,
        permissions: list[str] = PERMISSIONS,
        activity_component: str = f"{APPLICATION_ID}/com.bitchat.android.MainActivity",
    ):
        self.serial = serial
        self.alias = alias
        self.package = package
        self.hook_action = hook_action
        self.hook_component = hook_component
        self.permissions = permissions
        self.activity_component = activity_component

    # -- app lifecycle ------------------------------------------------------

    def install(self, apk: Path) -> None:
        result = subprocess.run(
            [find_adb(), "-s", self.serial, "install", "-r", "-g", str(apk)],
            check=False, capture_output=True, text=True, timeout=300,
        )
        if result.returncode != 0 or "Success" not in result.stdout:
            raise MeshLabError(f"[{self.alias}] install failed: {result.stdout} {result.stderr}")

    def grant_permissions(self) -> None:
        for perm in self.permissions:
            subprocess.run(
                [find_adb(), "-s", self.serial, "shell", "pm", "grant", self.package, perm],
                check=False, capture_output=True, text=True, timeout=30,
            )

    def clear_app_data(self) -> None:
        _shell(self.serial, f"am force-stop {self.package}")
        output = _shell(self.serial, f"pm clear {self.package}")
        if "Success" not in output:
            raise MeshLabError(f"[{self.alias}] pm clear failed: {output}")

    def force_stop(self) -> None:
        _shell(self.serial, f"am force-stop {self.package}")

    def launch(self) -> None:
        """Launch the app and verify it is actually top-resumed.

        A background/cached process can be frozen by the system (observed on Wear OS),
        which silently hangs test-hook commands; the foreground activity (and the FGS it
        starts) keeps the process unfrozen.
        """
        for _attempt in range(3):
            _shell(self.serial, f"monkey -p {self.package} -c android.intent.category.LAUNCHER 1")
            time.sleep(3)
            try:
                top = _shell(
                    self.serial,
                    "dumpsys activity activities | grep topResumedActivity",
                )
                if self.package in top:
                    return
            except Exception:
                pass
            _shell(self.serial, f"am start -n {self.activity_component}")
            time.sleep(3)

    def wake(self) -> None:
        """Keep the screen on and the app foregrounded (full-power BLE duty cycle).

        A backgrounded app drops to POWER_SAVER (1 s scan per 60 s), which makes
        mesh reformation after restarts take minutes and scenarios flaky.
        `svc power stayon` only applies while charging, so also stretch the
        screen timeout as a fallback.
        """
        _shell(self.serial, "svc power stayon true")
        _shell(self.serial, "settings put system screen_off_timeout 600000")
        subprocess.run(
            [find_adb(), "-s", self.serial, "shell", "locksettings", "set-disabled", "true"],
            check=False, capture_output=True, text=True, timeout=30,
        )
        _shell(self.serial, "input keyevent KEYCODE_WAKEUP")
        _shell(self.serial, "wm dismiss-keyguard")
        _shell(self.serial, "input keyevent 82")  # dismiss non-secure keyguard
        _shell(self.serial, "input swipe 500 1500 500 400")  # swipe-up dismiss

    def reset_bluetooth(self) -> None:
        """Cycle the BT adapter; clears zombie GATT connections from peer restarts."""
        _shell(self.serial, "svc bluetooth disable")
        time.sleep(2)
        _shell(self.serial, "svc bluetooth enable")
        time.sleep(3)

    def enable_bluetooth(self) -> None:
        subprocess.run(
            [find_adb(), "-s", self.serial, "shell", "svc", "bluetooth", "enable"],
            check=False, capture_output=True, text=True, timeout=30,
        )

    # -- fixtures -----------------------------------------------------------

    def push_fixture(self, local: Path, name: str | None = None) -> str:
        """Stage a fixture inside the app sandbox and return its app-readable path.

        adb push lands files as shell:ext_data_rw, which the app cannot read
        through the FUSE Android/data mount, so the bytes are piped through
        the shell into the app's own cache directory via run-as.
        """
        fname = name or local.name
        tmp = f"{DEVICE_TMP_DIR}/{fname}"
        _shell(self.serial, f"mkdir -p {DEVICE_TMP_DIR}")
        result = subprocess.run(
            [find_adb(), "-s", self.serial, "push", str(local), tmp],
            check=False, capture_output=True, text=True, timeout=120,
        )
        if result.returncode != 0:
            raise MeshLabError(f"[{self.alias}] push failed: {result.stderr}")
        fixture_dir = f"/data/data/{self.package}/cache/fixtures"
        target = f"{fixture_dir}/{fname}"
        _shell(
            self.serial,
            f"run-as {self.package} mkdir -p {fixture_dir} && "
            f"cat {tmp} | run-as {self.package} sh -c 'cat > {target}' && rm -f {tmp}",
        )
        return target

    def clear_incoming(self) -> None:
        _shell(
            self.serial,
            f"run-as {self.package} rm -rf cache/files/incoming cache/images/incoming",
        )

    # -- test hook commands -------------------------------------------------

    def cmd(self, cmd: str, timeout_ms: int = 60_000, **extras: object) -> dict:
        """Send a test-hook command and poll for its JSON result."""
        cmd_id = uuid.uuid4().hex[:12]
        _shell(self.serial, f"run-as {self.package} rm -f {RESULTS_DIR}/{cmd_id}.json")

        args = [
            "am", "broadcast", "-a", self.hook_action,
            "-n", self.hook_component,
            "--es", "cmd", cmd,
            "--es", "id", cmd_id,
            "--el", "timeout_ms", str(timeout_ms),
            "--el", "overall_timeout_ms", str(timeout_ms + 30_000),
        ]
        for key, value in extras.items():
            if value is None:
                continue
            if isinstance(value, bool):
                args += ["--ez", key, "true" if value else "false"]
            elif isinstance(value, int):
                # `am` stores --el as Long and --ei as Integer; on-device
                # readers use getIntExtra, so int extras must go via --ei.
                args += ["--ei", key, str(value)]
            else:
                args += ["--es", key, str(value)]
        try:
            _shell(self.serial, " ".join(shlex.quote(a) for a in args))
        except Exception as error:
            # The shell occasionally hangs even though the broadcast was delivered;
            # fall through to result polling, which is the authoritative channel.
            print(f"[{self.alias}] warning: broadcast send for '{cmd}' raised: {error}", file=sys.stderr)

        deadline = time.monotonic() + (timeout_ms + 60_000) / 1000
        while time.monotonic() < deadline:
            try:
                raw = _shell(self.serial, f"run-as {self.package} cat {RESULTS_DIR}/{cmd_id}.json")
                if raw.strip().startswith("{"):
                    return json.loads(raw)
            except Exception:
                pass
            time.sleep(1.0)
        raise MeshLabError(f"[{self.alias}] timed out waiting for result of '{cmd}' ({cmd_id})")

    def cmd_ok(self, cmd: str, timeout_ms: int = 60_000, **extras: object) -> dict:
        result = self.cmd(cmd, timeout_ms=timeout_ms, **extras)
        if result.get("status") != "ok":
            raise MeshLabError(f"[{self.alias}] '{cmd}' failed: {result}")
        return result

    def logcat_dump(self, lines: int = 200) -> str:
        return _shell(self.serial, f"logcat -d -t {lines}")


class WatchDevice(Device):
    """Pixel Watch running the Wear OS debug build.

    Same test-hook protocol as the phone; different package/hook, a smaller permission
    set (Bluetooth + notifications only), and wake tweaks that skip phone-only keyguard
    commands. File-transfer scenarios are not supported on the watch yet (M5 deferred).
    """

    def __init__(self, serial: str, alias: str = "watch"):
        super().__init__(
            serial,
            alias,
            package=WATCH_APPLICATION_ID,
            hook_action=WATCH_TEST_HOOK_ACTION,
            hook_component=WATCH_TEST_HOOK_COMPONENT,
            permissions=WATCH_PERMISSIONS,
            activity_component=f"{WATCH_APPLICATION_ID}/com.bitchat.watch.MainActivity",
        )

    def wake(self) -> None:
        # Keep the screen on while on the charging puck; otherwise Wear shows the
        # charging activity on top, our app loses foreground, and the OS freezes the
        # process (cached-app freezer), silently hanging test-hook commands.
        _shell(self.serial, "settings put global stay_on_while_plugged_in 3")
        _shell(self.serial, "svc power stayon true")
        _shell(self.serial, "settings put system screen_off_timeout 600000")
        _shell(self.serial, "input keyevent KEYCODE_WAKEUP")


# MARK: - fixtures

FIXTURE_SIZES = {
    "small_1k.bin": 1_024,
    "medium_512k.bin": 512 * 1_024,
    "large_2m.bin": 2 * 1_024 * 1_024,
}


def make_fixtures(directory: Path, seed: int = 1337, names: list[str] | None = None) -> dict[str, dict]:
    directory.mkdir(parents=True, exist_ok=True)
    fixtures = {}
    rng = random.Random(seed)
    for name, size in FIXTURE_SIZES.items():
        if names is not None and name not in names:
            rng.randbytes(size)  # keep the stream deterministic across subsets
            continue
        path = directory / name
        data = rng.randbytes(size)
        path.write_bytes(data)
        fixtures[name] = {"path": path, "sha256": hashlib.sha256(data).hexdigest(), "bytes": size}
    return fixtures


def make_private_media_fixtures(directory: Path, seed: int = 7331) -> dict[str, dict]:
    """Small attachment fixtures covering every private-media UI type."""
    directory.mkdir(parents=True, exist_ok=True)
    fixtures = {}
    rng = random.Random(seed)
    for name, mime in (
        ("voice_note.m4a", "audio/mp4"),
        ("image_note.jpg", "image/jpeg"),
        ("document_note.txt", "text/plain"),
    ):
        path = directory / name
        data = rng.randbytes(1_024)
        path.write_bytes(data)
        fixtures[name] = {
            "path": path,
            "sha256": hashlib.sha256(data).hexdigest(),
            "bytes": len(data),
            "mime": mime,
        }
    return fixtures


# MARK: - setup

def setup_pair(
    a: Device,
    b: Device,
    apk_a: Path | None,
    nickname_a: str,
    nickname_b: str,
    apk_b: Path | None = None,
) -> None:
    if apk_b is None:
        apk_b = apk_a
    for device, nickname, apk in ((a, nickname_a, apk_a), (b, nickname_b, apk_b)):
        device.reset_bluetooth()
        device.enable_bluetooth()
        if apk is not None:
            device.install(apk)
        device.clear_app_data()
        device.grant_permissions()
        device.wake()
        device.launch()
        device.cmd_ok("start")
        device.cmd_ok("set_nickname", name=nickname)
    wait_for_mutual_discovery(a, b)


def whoami(device: Device) -> dict:
    return device.cmd_ok("whoami")


def wait_for_peer(device: Device, peer_id: str, timeout_s: int = 90) -> dict:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        result = device.cmd_ok("peers")
        for peer in result.get("peers", []):
            if peer.get("id") == peer_id:
                return peer
        device.cmd_ok("announce")
        time.sleep(3)
    raise MeshLabError(f"[{device.alias}] peer {peer_id} not discovered within {timeout_s}s")


def wait_for_mutual_discovery(a: Device, b: Device) -> None:
    id_a = whoami(a)["peer_id"]
    id_b = whoami(b)["peer_id"]
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        fa = pool.submit(wait_for_peer, a, id_b)
        fb = pool.submit(wait_for_peer, b, id_a)
        fa.result()
        fb.result()


# MARK: - scenarios

def scenario_dm(a: Device, b: Device) -> dict:
    """Handshake, then exchange DMs in both directions with content assertions."""
    id_a = whoami(a)["peer_id"]
    id_b = whoami(b)["peer_id"]

    hs = a.cmd_ok("handshake", timeout_ms=60_000, peer=id_b)
    hs_back = b.cmd_ok("handshake", timeout_ms=60_000, peer=id_a)

    token_ab = f"dm-{uuid.uuid4().hex[:8]}"
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(b.cmd_ok, "dm_recv", 60_000, peer=id_a, contains=token_ab)
        time.sleep(2)
        send = pool.submit(a.cmd_ok, "dm_send", 30_000, peer=id_b, content=f"hello b {token_ab}")
        recv_result, send_result = recv.result(), send.result()
    assert token_ab in recv_result["content"], recv_result

    token_ba = f"dm-{uuid.uuid4().hex[:8]}"
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(a.cmd_ok, "dm_recv", 60_000, peer=id_b, contains=token_ba)
        time.sleep(2)
        send = pool.submit(b.cmd_ok, "dm_send", 30_000, peer=id_a, content=f"hello a {token_ba}")
        recv_result2, send_result2 = recv.result(), send.result()
    assert token_ba in recv_result2["content"], recv_result2

    return {
        "handshake_a_to_b": hs, "handshake_b_to_a": hs_back,
        "a_to_b": {"send": send_result, "recv": recv_result},
        "b_to_a": {"send": send_result2, "recv": recv_result2},
    }


def scenario_favorite_verification(a: Device, b: Device) -> dict:
    """Assert the three-state favorite exchange and local cryptographic verification."""
    id_a = whoami(a)["peer_id"]
    id_b = whoami(b)["peer_id"]
    identity_a = whoami(a)["identity_fingerprint"]

    a.cmd_ok("handshake", timeout_ms=60_000, peer=id_b)
    b.cmd_ok("handshake", timeout_ms=60_000, peer=id_a)

    def wait_for_status(
        device: Device,
        command: str,
        peer_id: str,
        predicate,
        timeout_s: int = 30,
    ) -> dict:
        deadline = time.monotonic() + timeout_s
        last: dict = {}
        while time.monotonic() < deadline:
            last = device.cmd_ok(command, peer=peer_id)
            if predicate(last):
                return last
            time.sleep(1)
        raise MeshLabError(
            f"[{device.alias}] {command} did not reach the expected state: {last}"
        )

    # Start from a known non-favorite relationship without clearing either app's data.
    a.cmd_ok("favorite_set", peer=id_b, enabled=False)
    b.cmd_ok("favorite_set", peer=id_a, enabled=False)
    neutral_a = wait_for_status(
        a,
        "favorite_status",
        id_b,
        lambda state: not state["is_favorite"] and not state["they_favorited_us"],
    )
    neutral_b = wait_for_status(
        b,
        "favorite_status",
        id_a,
        lambda state: not state["is_favorite"] and not state["they_favorited_us"],
    )

    # A favorites B. B must show the orange outline while its own favorite remains false.
    a.cmd_ok("favorite_set", peer=id_b, enabled=True)
    received_only = wait_for_status(
        b,
        "favorite_status",
        id_a,
        lambda state: (
            not state["is_favorite"]
            and state["they_favorited_us"]
            and state["star_state"] == "outlined_orange"
        ),
    )

    # B favorites back. Both relationships become mutual and B's star becomes filled.
    b.cmd_ok("favorite_set", peer=id_a, enabled=True)
    mutual_b = wait_for_status(
        b,
        "favorite_status",
        id_a,
        lambda state: state["is_mutual"] and state["star_state"] == "filled",
    )
    mutual_a = wait_for_status(
        a,
        "favorite_status",
        id_b,
        lambda state: state["is_mutual"] and state["star_state"] == "filled",
    )

    # The code B displays for A must be A's SHA-256 Noise identity fingerprint.
    verification_before = b.cmd_ok("verification_status", peer=id_a)
    if verification_before.get("fingerprint") != identity_a:
        raise MeshLabError("displayed verification fingerprint does not match peer identity")
    b.cmd_ok("verification_set", peer=id_a, enabled=True)
    verification_after = wait_for_status(
        b,
        "verification_status",
        id_a,
        lambda state: state["verified"],
    )

    return {
        "neutral": {"a": neutral_a, "b": neutral_b},
        "received_favorite": received_only,
        "mutual": {"a": mutual_a, "b": mutual_b},
        "verification": {
            "fingerprint_matches_peer_identity": True,
            "before": verification_before,
            "after": verification_after,
        },
    }


def scenario_broadcast(a: Device, b: Device) -> dict:
    """Public broadcast from A received by B."""
    id_a = whoami(a)["peer_id"]
    token = f"bc-{uuid.uuid4().hex[:8]}"
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(b.cmd_ok, "msg_recv", 60_000, contains=token)
        time.sleep(2)
        send = pool.submit(a.cmd_ok, "broadcast_msg", 30_000, content=f"broadcast {token}")
        recv_result, send_result = recv.result(), send.result()
    assert recv_result["from"] == id_a, recv_result
    return {"send": send_result, "recv": recv_result}


def scenario_broadcast_spam(a: Device, b: Device) -> dict:
    """Spam filter on B: two near-copies from A are shown, the third is hidden, and A's next
    ordinary message is still shown. Needs B's spam filter on, default limits, bypass off."""
    id_a = whoami(a)["peer_id"]
    # A fresh 32-character body per run keeps earlier runs out of B's ten-minute repeat window.
    token = uuid.uuid4().hex[:16]
    copies = [f"{token}{token} copy {mark}" for mark in "ABC"]
    control = f"control {token} with different words, still delivered"
    expected = [True, True, False, True]
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        recvs = [pool.submit(b.cmd, "msg_recv", 45_000, contains=text) for text in [*copies, control]]
        time.sleep(2)
        for text in [*copies, control]:
            a.cmd_ok("broadcast_msg", 30_000, content=text)
        results = [recv.result() for recv in recvs]
    delivered = [result.get("status") == "ok" for result in results]
    if delivered != expected:
        raise MeshLabError(f"expected delivery {expected} for copies A-C and control, got {delivered}")
    for result in results:
        if result.get("status") == "ok":
            assert result["from"] == id_a, result
    return {"delivered": delivered}


def _ptt_one_way(
    sender: Device,
    receiver: Device,
    sender_id: str,
    receiver_id: str,
    scope: str,
    group: str | None = None,
) -> dict:
    # Long enough to expose sustained GATT/codec backpressure while remaining a quick gate.
    send_args: dict[str, object] = {"duration_ms": 3_000}
    if scope == "dm":
        send_args["peer"] = receiver_id
    elif scope == "group":
        send_args["group"] = group
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(
            receiver.cmd_ok,
            "ptt_recv",
            90_000 if scope == "group" else 240_000,
            peer=sender_id,
            scope=scope,
        )
        time.sleep(2)
        send = pool.submit(sender.cmd_ok, "ptt_send", 240_000, **send_args)
        recv_result, send_result = recv.result(), send.result()
    if not recv_result.get("live_observed") or recv_result.get("frames", 0) <= 0:
        raise MeshLabError(f"live {scope} burst was not assembled before fallback: {recv_result}")
    if recv_result.get("burst_id") != send_result.get("burst_id"):
        raise MeshLabError(
            f"live {scope} burst/final-note identity mismatch: send={send_result} recv={recv_result}"
        )
    encoded = int(send_result.get("encoded_frames", 0))
    queued = int(send_result.get("queued_pcm_frames", 0))
    sent_packets = int(send_result.get("data_packets", 0))
    received_packets = int(recv_result.get("data_packets", 0))
    expected_packets = int(recv_result.get("expected_packets", 0))
    missing_packets = int(recv_result.get("missing_packets", -1))
    received_frames = int(recv_result.get("frames", 0))
    if int(send_result.get("dropped_oversize_frames", -1)) != 0:
        raise MeshLabError(f"live {scope} encoder produced an unsent AAC frame: {send_result}")
    # AAC encoders may emit up to two priming access units in addition to one unit per PCM block.
    if queued <= 0 or encoded < queued or encoded > queued + 2 or sent_packets != encoded:
        raise MeshLabError(f"live {scope} encoder/packetizer continuity failed: {send_result}")
    outbound_packets = int(send_result.get("outbound_packets", 0))
    delivered_packets = int(send_result.get("delivered_packets", -1))
    if outbound_packets != delivered_packets or outbound_packets != sent_packets + 2:
        raise MeshLabError(f"live {scope} network dispatch did not drain in order: {send_result}")
    minimum_realtime_pcm_frames = int(3_000 / 64) - 2
    if queued < minimum_realtime_pcm_frames:
        raise MeshLabError(f"live {scope} capture fell behind real time: {send_result}")
    if missing_packets != 0:
        raise MeshLabError(f"live {scope} burst contained sequence gaps: {recv_result}")
    if not (received_packets == expected_packets == sent_packets and received_frames == encoded):
        raise MeshLabError(
            f"live {scope} frame counts differ across the physical link: "
            f"send={send_result} recv={recv_result}"
        )
    decoded_samples = int(recv_result.get("decoded_samples", 0))
    if decoded_samples < max(1, received_frames - 2) * 1_024:
        raise MeshLabError(f"live {scope} decoded PCM is truncated: {recv_result}")
    rms = float(recv_result.get("rms", 0.0))
    silent_fraction = float(recv_result.get("silent_block_fraction", 1.0))
    longest_silent_run = int(recv_result.get("longest_silent_block_run", 999))
    crossings_per_second = float(recv_result.get("zero_crossings_per_second", 0.0))
    if rms < 0.05 or silent_fraction > 0.10 or longest_silent_run > 2:
        raise MeshLabError(f"live {scope} decoded tone is silent or broken up: {recv_result}")
    if not 650.0 <= crossings_per_second <= 1_150.0:
        raise MeshLabError(f"live {scope} decoded tone continuity is distorted: {recv_result}")
    return {"send": send_result, "recv": recv_result}


def _assert_tone_quality(recv_result: dict, label: str, min_decoded_samples: int) -> None:
    decoded_samples = int(recv_result.get("decoded_samples", 0))
    if decoded_samples < min_decoded_samples:
        raise MeshLabError(f"{label} decoded PCM is truncated ({decoded_samples} < {min_decoded_samples}): {recv_result}")
    rms = float(recv_result.get("rms", 0.0))
    silent_fraction = float(recv_result.get("silent_block_fraction", 1.0))
    longest_silent_run = int(recv_result.get("longest_silent_block_run", 999))
    crossings_per_second = float(recv_result.get("zero_crossings_per_second", 0.0))
    if rms < 0.05 or silent_fraction > 0.10 or longest_silent_run > 2:
        raise MeshLabError(f"{label} decoded tone is silent or broken up: {recv_result}")
    if not 650.0 <= crossings_per_second <= 1_150.0:
        raise MeshLabError(f"{label} decoded tone continuity is distorted: {recv_result}")


def _wait_group_routes(
    device: Device,
    group: str,
    predicate,
    description: str,
    timeout_s: int = 60,
) -> dict:
    deadline = time.monotonic() + timeout_s
    last: dict = {}
    while time.monotonic() < deadline:
        last = device.cmd_ok("group_routes", group=group)
        if predicate(last):
            return last
        time.sleep(1.5)
    raise MeshLabError(f"[{device.alias}] group_routes did not reach ({description}) within {timeout_s}s: {last}")


def _ptt_walkie_ble_one_way(
    sender: Device,
    receiver: Device,
    sender_id: str,
    group: str,
    label: str,
) -> dict:
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(
            receiver.cmd_ok,
            "ptt_recv",
            120_000,
            peer=sender_id,
            scope="group",
            expect_transport="any",
        )
        time.sleep(2)
        send = pool.submit(sender.cmd_ok, "ptt_send", 240_000, group=group, duration_ms=3_000)
        recv_result, send_result = recv.result(), send.result()
    if not send_result.get("live") or send_result.get("listeners") != 1:
        raise MeshLabError(f"{label} expected live BLE group send with 1 listener: {send_result}")
    if not recv_result.get("live_observed") or int(recv_result.get("missing_packets", -1)) != 0:
        raise MeshLabError(f"{label} expected gap-free BLE live receive: {recv_result}")
    if recv_result.get("burst_id") != send_result.get("burst_id"):
        raise MeshLabError(f"{label} burst ID mismatch: send={send_result} recv={recv_result}")
    if not recv_result.get("note_absorbed"):
        raise MeshLabError(f"{label} expected Blossom finalized note to be absorbed: {recv_result}")
    if recv_result.get("internet_played") or int(recv_result.get("internet_played_count", -1)) != 0:
        raise MeshLabError(f"{label} unexpected double playback over internet after BLE: {recv_result}")
    if recv_result.get("conversations") != [group]:
        raise MeshLabError(f"{label} expected exactly 1 row in group (0 in DM): {recv_result}")
    received_frames = int(recv_result.get("frames", 0))
    _assert_tone_quality(recv_result, label, min_decoded_samples=max(1, received_frames - 2) * 1_024)
    return {"send": send_result, "recv": recv_result}


def _ptt_walkie_internet_one_way(
    sender: Device,
    receiver: Device,
    sender_id: str,
    group: str,
    label: str,
) -> dict:
    sender.cmd_ok("nostr_status", timeout_ms=60_000, wait_connected=True)
    receiver.cmd_ok("nostr_status", timeout_ms=60_000, wait_connected=True)
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(
            receiver.cmd_ok,
            "ptt_recv",
            180_000,
            peer=sender_id,
            scope="group",
            expect_transport="internet",
        )
        time.sleep(2)
        send = pool.submit(
            sender.cmd_ok,
            "ptt_send",
            240_000,
            group=group,
            duration_ms=3_000,
            allow_internet_fallback=True,
        )
        send_result = send.result()
        recv_result = recv.result()
    if send_result.get("live") or send_result.get("transport") != "internet":
        raise MeshLabError(f"{label} expected internet-only send: {send_result}")
    if send_result.get("listeners") != 0 or send_result.get("note_status") != "Sent":
        raise MeshLabError(f"{label} expected 0 BLE listeners and Sent status over internet: {send_result}")
    if recv_result.get("transport") != "internet" or not recv_result.get("internet_played"):
        raise MeshLabError(f"{label} expected internet playback: {recv_result}")
    if recv_result.get("live_observed"):
        raise MeshLabError(f"{label} unexpected BLE live observation while BLE disabled: {recv_result}")
    if int(recv_result.get("started_count", -1)) != 1 or int(recv_result.get("internet_played_count", -1)) != 1:
        raise MeshLabError(f"{label} expected exactly 1 internet playback with zero conflict: {recv_result}")
    if recv_result.get("burst_id") != send_result.get("burst_id"):
        raise MeshLabError(f"{label} burst ID mismatch: send={send_result} recv={recv_result}")
    if recv_result.get("conversations") != [group]:
        raise MeshLabError(f"{label} expected exactly 1 row in group (0 in DM): {recv_result}")
    # 3000 ms at 16 kHz is ~48,000 samples; allow modest codec priming/tail variance while catching truncation.
    _assert_tone_quality(recv_result, label, min_decoded_samples=30_000)
    return {"send": send_result, "recv": recv_result}


def scenario_walkie_internet_fallback(a: Device, b: Device) -> dict:
    """Private-group walkie-talkie across BLE+Internet, Internet-only fallback, and BLE return.

    Requires internet/Nostr + Blossom connectivity on both lab phones.
    """
    nostr_a = a.cmd_ok("nostr_status", timeout_ms=60_000, wait_connected=True)
    nostr_b = b.cmd_ok("nostr_status", timeout_ms=60_000, wait_connected=True)
    if not nostr_a.get("dm_relay_connected") or not nostr_b.get("dm_relay_connected"):
        raise MeshLabError(f"Nostr DM relays not connected: a={nostr_a} b={nostr_b}")

    id_a, id_b = whoami(a), whoami(b)
    peer_a, peer_b = id_a["peer_id"], id_b["peer_id"]
    group, _ = _create_group(a, b, id_a, id_b)
    steps: dict[str, object] = {"nostr": {"a": nostr_a, "b": nostr_b}}
    try:
        a.cmd_ok("walkie_tune", scope="group", peer=group, foreground=True)
        b.cmd_ok("walkie_tune", scope="group", peer=group, foreground=True)

        # Phase 1 — BLE + Internet (baseline & verified Nostr route learning in both directions).
        phase1_ab = _ptt_walkie_ble_one_way(a, b, peer_a, group, "phase1_ble_a_to_b")
        phase1_ba = _ptt_walkie_ble_one_way(b, a, peer_b, group, "phase1_ble_b_to_a")
        routes_a_p1 = _wait_group_routes(
            a, group, lambda r: r.get("internet_listeners", 0) >= 1, "internet_listeners >= 1", timeout_s=60
        )
        routes_b_p1 = _wait_group_routes(
            b, group, lambda r: r.get("internet_listeners", 0) >= 1, "internet_listeners >= 1", timeout_s=60
        )
        steps["phase1_ble_baseline"] = {
            "a_to_b": phase1_ab,
            "b_to_a": phase1_ba,
            "routes": {"a": routes_a_p1, "b": routes_b_p1},
        }

        # Phase 2 — BLE disabled on B (out of Bluetooth range, Internet fallback via Nostr + Blossom).
        b.cmd_ok("ble", enabled=False)
        routes_a_p2 = _wait_group_routes(
            a,
            group,
            lambda r: r.get("live_listeners") == 0 and r.get("internet_listeners", 0) >= 1,
            "live_listeners == 0 and internet_listeners >= 1",
            timeout_s=60,
        )
        routes_b_p2 = _wait_group_routes(
            b,
            group,
            lambda r: r.get("live_listeners") == 0 and r.get("internet_listeners", 0) >= 1,
            "live_listeners == 0 and internet_listeners >= 1",
            timeout_s=60,
        )
        phase2_ab = _ptt_walkie_internet_one_way(a, b, peer_a, group, "phase2_internet_a_to_b")
        phase2_ba = _ptt_walkie_internet_one_way(b, a, peer_b, group, "phase2_internet_b_to_a")
        count_a_after_p2 = a.cmd_ok("group_routes", group=group)["message_count"]
        count_b_after_p2 = b.cmd_ok("group_routes", group=group)["message_count"]
        steps["phase2_internet_fallback"] = {
            "routes_before": {"a": routes_a_p2, "b": routes_b_p2},
            "a_to_b": phase2_ab,
            "b_to_a": phase2_ba,
            "message_counts": {"a": count_a_after_p2, "b": count_b_after_p2},
        }

        # Phase 3 — BLE re-enabled on B (back in Bluetooth range, zero duplicate replay or conflict).
        b.cmd_ok("ble", enabled=True)
        ensure_direct_link(a, b, peer_a, peer_b)
        force_handshake(a, peer_b)
        force_handshake(b, peer_a)
        routes_a_p3 = _wait_group_routes(
            a, group, lambda r: r.get("live_listeners") == 1, "live_listeners == 1", timeout_s=60
        )
        routes_b_p3 = _wait_group_routes(
            b, group, lambda r: r.get("live_listeners") == 1, "live_listeners == 1", timeout_s=60
        )
        time.sleep(3)
        count_a_reconnected = a.cmd_ok("group_routes", group=group)["message_count"]
        count_b_reconnected = b.cmd_ok("group_routes", group=group)["message_count"]
        if count_a_reconnected != count_a_after_p2 or count_b_reconnected != count_b_after_p2:
            raise MeshLabError(
                f"duplicate replay after BLE reconnect: "
                f"a={count_a_after_p2}->{count_a_reconnected}, b={count_b_after_p2}->{count_b_reconnected}"
            )
        phase3_ab = _ptt_walkie_ble_one_way(a, b, peer_a, group, "phase3_ble_return_a_to_b")
        phase3_ba = _ptt_walkie_ble_one_way(b, a, peer_b, group, "phase3_ble_return_b_to_a")
        steps["phase3_ble_return"] = {
            "routes_after_reconnect": {"a": routes_a_p3, "b": routes_b_p3},
            "message_counts_before_phase3_bursts": {"a": count_a_reconnected, "b": count_b_reconnected},
            "a_to_b": phase3_ab,
            "b_to_a": phase3_ba,
        }
        return steps
    finally:
        for device in (a, b):
            try:
                device.cmd("ble", enabled=True)
            except Exception:
                pass
            try:
                device.cmd("walkie_tune", clear=True)
            except Exception:
                pass
            try:
                device.cmd("group_leave", group=group)
            except Exception:
                pass


def scenario_ptt_dm(a: Device, b: Device) -> dict:
    """Gap-free Noise-encrypted PTT tone plus finalized note in both directions."""
    id_a = whoami(a)["peer_id"]
    id_b = whoami(b)["peer_id"]
    a.cmd_ok("handshake", timeout_ms=60_000, peer=id_b)
    b.cmd_ok("handshake", timeout_ms=60_000, peer=id_a)
    return {
        "a_to_b": _ptt_one_way(a, b, id_a, id_b, "dm"),
        "b_to_a": _ptt_one_way(b, a, id_b, id_a, "dm"),
    }


def _create_group(a: Device, b: Device, id_a: dict, id_b: dict) -> tuple[str, dict]:
    """A founds a group with B in it. Returns its conversation ID and the creation result."""
    ensure_direct_link(a, b, id_a["peer_id"], id_b["peer_id"])
    force_handshake(a, id_b["peer_id"])
    fp_b = id_b["identity_fingerprint"].lower()
    deadline = time.monotonic() + 60
    while fp_b not in a.cmd_ok("group_candidates")["candidates"]:
        if time.monotonic() > deadline:
            raise MeshLabError("B never became an invite candidate on A")
        time.sleep(2)
    created = a.cmd_ok("group_create", name="Mesh Lab", invitees=fp_b)
    group = created["group"]
    _group_wait(b, group, epoch=2)
    return group, created


def _ptt_group_one_way(sender: Device, receiver: Device, sender_id: str, receiver_id: str, group: str) -> dict:
    result = _ptt_one_way(sender, receiver, sender_id, receiver_id, "group", group)
    send, recv = result["send"], result["recv"]
    if send.get("listeners") != 1:
        raise MeshLabError(f"group burst did not have exactly one listener: {send}")
    # One row, in the group. Never in the direct conversation with the sender.
    if recv.get("conversations") != [group]:
        raise MeshLabError(f"group burst is not shown once in its group: {recv}")
    # The note needs the internet on both phones, so "note_absorbed" is reported, not required.
    return result


def scenario_ptt_group(a: Device, b: Device) -> dict:
    """Gap-free live tone in a private group in both directions, until B is removed."""
    id_a, id_b = whoami(a), whoami(b)
    group, _ = _create_group(a, b, id_a, id_b)
    peer_a, peer_b = id_a["peer_id"], id_b["peer_id"]
    try:
        steps: dict[str, object] = {
            "a_to_b": _ptt_group_one_way(a, b, peer_a, peer_b, group),
            "b_to_a": _ptt_group_one_way(b, a, peer_b, peer_a, group),
        }
        a.cmd_ok("group_remove", group=group, fingerprint=id_b["identity_fingerprint"].lower())
        _group_wait(b, group, absent=True)
        for device in (a, b):
            refused = device.cmd("ptt_send", 30_000, group=group, duration_ms=1_000)
            if refused.get("status") == "ok":
                raise MeshLabError(f"[{device.alias}] still speaks live after the removal: {refused}")
        steps["after_removal"] = "neither phone speaks live"
        return steps
    finally:
        # B accepts only a few groups of one founder, so a failed run must not leave its own.
        for device in (a, b):
            device.cmd("group_leave", group=group)


def scenario_ptt_broadcast(a: Device, b: Device) -> dict:
    """Gap-free signed public PTT tone plus finalized note in both directions."""
    id_a = whoami(a)["peer_id"]
    id_b = whoami(b)["peer_id"]
    return {
        "a_to_b": _ptt_one_way(a, b, id_a, id_b, "public"),
        "b_to_a": _ptt_one_way(b, a, id_b, id_a, "public"),
    }


def scenario_file(
    a: Device,
    b: Device,
    fixtures: dict[str, dict],
    private: bool = False,
    recipient: str | None = None,
) -> dict:
    """File transfer A -> B with sha256 integrity verification."""
    id_b = whoami(b)["peer_id"]
    b.clear_incoming()  # avoid name-uniquified collisions across runs
    results = {}
    for name, fixture in fixtures.items():
        remote = a.push_fixture(fixture["path"])
        send_kwargs: dict[str, object] = {"path": remote}
        if private:
            send_kwargs["peer"] = recipient or id_b
        if fixture.get("mime"):
            send_kwargs["mime"] = fixture["mime"]
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            recv = pool.submit(b.cmd_ok, "file_recv", 240_000, name_contains=name)
            time.sleep(2)
            send = pool.submit(a.cmd_ok, "file_send", 240_000, **send_kwargs)
            recv_result, send_result = recv.result(), send.result()
        digest_ok = recv_result["sha256"] == fixture["sha256"]
        results[name] = {
            "send": send_result, "recv": recv_result,
            "expected_sha256": fixture["sha256"], "digest_match": digest_ok,
        }
        if not digest_ok:
            raise MeshLabError(
                f"file '{name}' digest mismatch: {recv_result['sha256']} != {fixture['sha256']}"
            )
    return results


def scenario_private_media(a: Device, b: Device) -> dict:
    """Voice, image, and generic file sends through the private-chat contact ID."""
    identity = whoami(b)
    noise_public_key = bytes.fromhex(identity["noise_public_key"])
    conversation_id = f"contact_{hashlib.sha256(noise_public_key).hexdigest()}"
    fixtures = make_private_media_fixtures(
        Path(tempfile.mkdtemp(prefix="meshlab-private-media-"))
    )
    return scenario_file(
        a,
        b,
        fixtures,
        private=True,
        recipient=conversation_id,
    )


def scenario_raw(a: Device, b: Device) -> dict:
    """Raw packet injection (unsigned announce-type packet) reaches the mesh."""
    payload = b"meshlab-raw-" + uuid.uuid4().hex[:8].encode()
    result = a.cmd_ok("raw_send", 30_000, type="05", payload_hex=payload.hex())
    return {"send": result}


def _group(device: Device, group: str) -> dict | None:
    groups = device.cmd_ok("group_state")["groups"]
    return next((g for g in groups if g["group"] == group), None)


def _group_wait(device: Device, group: str, timeout_s: int = 90, **condition: object) -> dict:
    result = device.cmd("group_wait", timeout_s * 1000, group=group, **condition)
    if not result.get("reached"):
        raise MeshLabError(f"[{device.alias}] group did not reach {condition}")
    return result


def _group_message(sender: Device, receiver: Device, group: str, label: str) -> str:
    token = f"{label}-{uuid.uuid4().hex[:8]}"
    sender.cmd_ok("group_send", group=group, content=token)
    _group_wait(receiver, group, contains=token)
    return token


def scenario_group(a: Device, b: Device) -> dict:
    """Private group between two phones: invite, both directions, co-admin, restart, removal.

    A founds the group and invites B in one step. B is then made co-admin and demoted
    again, leaves range and comes back, restarts, and is finally removed. Each step checks
    the epoch on both phones and that messages arrive.
    """
    id_a, id_b = whoami(a), whoami(b)
    fp_a, fp_b = id_a["identity_fingerprint"].lower(), id_b["identity_fingerprint"].lower()
    group, created = _create_group(a, b, id_a, id_b)
    steps: dict[str, object] = {"created": created["message"]}

    steps["a_to_b"] = _group_message(a, b, group, "a")
    steps["b_to_a"] = _group_message(b, a, group, "b")

    a.cmd_ok("group_admin", group=group, fingerprint=fp_b, enabled=True)
    state_b = _group_wait(b, group, epoch=3)
    assert fp_b in _group(b, group)["admins"], state_b
    a.cmd_ok("group_admin", group=group, fingerprint=fp_b, enabled=False)
    _group_wait(b, group, epoch=4)
    assert fp_b not in _group(b, group)["admins"]
    assert _group(b, group)["creator"] == fp_a
    steps["co_admin"] = "promoted and demoted"

    # Out of range: the message waits on A and arrives once B is back.
    b.cmd_ok("ble", enabled=False)
    away = f"away-{uuid.uuid4().hex[:8]}"
    a.cmd_ok("group_send", group=group, content=away)
    time.sleep(5)
    b.cmd_ok("ble", enabled=True)
    ensure_direct_link(a, b, id_a["peer_id"], id_b["peer_id"])
    _group_wait(b, group, timeout_s=180, contains=away)
    steps["delivered_after_return"] = away

    # B restarts: group, key and history are read back from the sealed store.
    b.force_stop()
    b.launch()
    b.cmd_ok("start")
    after = _group(b, group)
    assert after is not None and after["epoch"] == 4, after
    assert any(m["content"] == away for m in after["messages"]), after
    ensure_direct_link(a, b, id_a["peer_id"], id_b["peer_id"])
    steps["after_restart"] = _group_message(b, a, group, "restart")

    a.cmd_ok("group_remove", group=group, fingerprint=fp_b)
    # The notice can be lost on a session that went stale while B restarted. A message B
    # cannot open then makes B ask for the key, and A answers with the notice again.
    a.cmd_ok("group_send", group=group, content=f"after-{uuid.uuid4().hex[:8]}")
    _group_wait(b, group, absent=True)
    assert _group(a, group)["epoch"] == 5
    steps["removed"] = True
    return steps


def _crew_pins(device: Device, group: str) -> list[dict]:
    return device.cmd_ok("crew_state").get("pins", {}).get(group, [])


def _crew_wait(device: Device, group: str, timeout_s: int = 90, **condition: object) -> dict:
    result = device.cmd("crew_wait", timeout_s * 1000, group=group, **condition)
    if not result.get("reached"):
        raise MeshLabError(f"[{device.alias}] crew radar did not reach {condition}: {result}")
    return result


def _assert_no_device_location_used(a: Device, b: Device) -> None:
    for dev in (a, b):
        state = dev.cmd_ok("crew_state")
        if state.get("locator_initialized") or state.get("app_location_enabled"):
            raise MeshLabError(f"[{dev.alias}] real device location gate was touched: {state}")


def scenario_crew(a: Device, b: Device) -> dict:
    """Crew Mode over physical BLE using strictly synthetic coordinates near 0°/0°.

    Exercises silent unfragmented live pins, non-queued offline pins vs queued pinless
    check-ins, bidirectional SOS/At-meetup check-ins with pins, offline check-in with pin
    failing instead of queuing, live-pin burst resilience without gossip eviction,
    memory-only wipe on process restart, and removal cleanup. Never reads device GPS.
    """
    id_a, id_b = whoami(a), whoami(b)
    fp_a, fp_b = id_a["identity_fingerprint"].lower(), id_b["identity_fingerprint"].lower()
    ensure_direct_link(a, b, id_a["peer_id"], id_b["peer_id"])
    force_handshake(a, id_b["peer_id"])

    deadline = time.monotonic() + 60
    while fp_b not in a.cmd_ok("group_candidates")["candidates"]:
        if time.monotonic() > deadline:
            raise MeshLabError("B never became an invite candidate on A")
        time.sleep(2)
    created = a.cmd_ok("group_create", name="Crew Lab", invitees=fp_b)
    group = created["group"]
    _group_wait(b, group, epoch=2)
    _assert_no_device_location_used(a, b)
    steps: dict[str, object] = {}

    # 1. Silent location pin A -> B: arrives on radar, zero chat messages.
    a.cmd_ok(
        "crew_send_pin",
        group=group,
        lat="0.001234",
        lon="-0.005678",
        accuracy=12,
        battery=83,
        ttl=120,
        via_relays=False,
    )
    _crew_wait(b, group, fingerprint=fp_a, lat_micro="1234", lon_micro="-5678")
    pin_on_b = next(p for p in _crew_pins(b, group) if p["fingerprint"] == fp_a)
    assert pin_on_b["accuracy"] == 12 and pin_on_b["battery"] == 83 and pin_on_b["ttl"] == 120, pin_on_b
    assert "checkin_status" not in pin_on_b, pin_on_b
    assert len(_group(b, group)["messages"]) == 0, _group(b, group)["messages"]
    assert len(_group(a, group)["messages"]) == 0, _group(a, group)["messages"]
    steps["silent_pin_a_to_b"] = True

    # 2. A goes offline: pinless SAFE check-in queues & delivers on return, offline silent pin does NOT.
    # Disabling BLE on the sender (A) also prevents any nearby third lab relay from caching A's broadcast.
    a.cmd_ok("ble", enabled=False)
    time.sleep(3)
    a.cmd_ok("crew_send_checkin", group=group, status_name="SAFE")
    a.cmd_ok(
        "crew_send_pin",
        group=group,
        lat="0.002000",
        lon="-0.002000",
        accuracy=10,
        battery=80,
        ttl=120,
        via_relays=False,
    )
    time.sleep(4)
    a.cmd_ok("ble", enabled=True)
    ensure_direct_link(a, b, id_a["peer_id"], id_b["peer_id"])
    _group_wait(b, group, timeout_s=180, contains="Safe")
    _crew_wait(b, group, fingerprint=fp_a, checkin_status="SAFE")
    pin_after_offline = next(p for p in _crew_pins(b, group) if p["fingerprint"] == fp_a)
    if pin_after_offline.get("lat_micro") == 2000:
        raise MeshLabError(f"Offline silent pin leaked into outbox/gossip: {pin_after_offline}")
    steps["offline_pinless_queued_and_pin_dropped"] = True

    # 3. Bidirectional check-ins WITH synthetic pins (SOS A -> B, AT_MEETUP B -> A).
    a.cmd_ok(
        "crew_send_checkin",
        group=group,
        status_name="SOS",
        lat="0.003000",
        lon="0.004000",
        accuracy=8,
        battery=42,
        ttl=120,
    )
    _group_wait(b, group, contains="SOS")
    _crew_wait(b, group, fingerprint=fp_a, lat_micro="3000", lon_micro="4000", checkin_status="SOS")
    b.cmd_ok(
        "crew_send_checkin",
        group=group,
        status_name="AT_MEETUP",
        lat="-0.001500",
        lon="0.002500",
        accuracy=15,
        battery=77,
        ttl=120,
    )
    _group_wait(a, group, contains="At meetup")
    _crew_wait(a, group, fingerprint=fp_b, lat_micro="-1500", lon_micro="2500", checkin_status="AT_MEETUP")
    steps["bidirectional_checkin_with_pins"] = True

    # 4. Check-in WITH coordinates while A is offline is marked Failed on A and never delivered on reconnect.
    a.cmd_ok("ble", enabled=False)
    # Wait past the 10-second BLE disconnect grace period so A knows B is offline.
    drop_deadline = time.monotonic() + 30
    while time.monotonic() < drop_deadline:
        peers_a = a.cmd_ok("peers").get("peers", [])
        peer_b_info = next((p for p in peers_a if p.get("id") == id_b["peer_id"]), None)
        if peer_b_info is None or not peer_b_info.get("connected"):
            break
        time.sleep(1.5)
    offline_checkin = a.cmd(
        "crew_send_checkin",
        group=group,
        status_name="MOVING",
        lat="0.009000",
        lon="0.009000",
        accuracy=9,
        battery=55,
        ttl=120,
        via_relays=False,
    )
    assert offline_checkin.get("status") == "error" and offline_checkin.get("sent") is False, offline_checkin
    assert offline_checkin.get("checkin_status") == "MOVING", offline_checkin
    moving_on_a = [m for m in _group(a, group)["messages"] if "On the move" in m["content"]]
    assert moving_on_a and moving_on_a[-1]["status"] == "Failed", moving_on_a
    time.sleep(3)
    a.cmd_ok("ble", enabled=True)
    ensure_direct_link(a, b, id_a["peer_id"], id_b["peer_id"])
    ctrl = _group_message(a, b, group, "crew-ctrl")
    if any("On the move" in m["content"] for m in _group(b, group)["messages"]):
        raise MeshLabError("Offline check-in with coordinates was queued/gossiped and delivered later")
    pin_on_b_ctrl = next(p for p in _crew_pins(b, group) if p["fingerprint"] == fp_a)
    if pin_on_b_ctrl.get("lat_micro") == 9000 or pin_on_b_ctrl.get("checkin_status") == "MOVING":
        raise MeshLabError(f"Offline check-in pin arrived on B after reconnect: {pin_on_b_ctrl}")
    steps["offline_checkin_with_pin_not_queued"] = ctrl

    # 5. Live-pin burst (15 sequential silent pins) does not pollute chat or disrupt group messaging.
    msg_count_before = len(_group(b, group)["messages"])
    for idx in range(1, 16):
        a.cmd_ok(
            "crew_send_pin",
            group=group,
            lat=f"{idx * 100 / 1_000_000:.6f}",
            lon="-0.000500",
            accuracy=7,
            battery=66,
            ttl=120,
            via_relays=False,
        )
        time.sleep(0.4)
    _crew_wait(b, group, fingerprint=fp_a, lat_micro="1500", lon_micro="-500")
    pin_after_burst = next(p for p in _crew_pins(b, group) if p["fingerprint"] == fp_a)
    assert pin_after_burst.get("checkin_status") == "SOS", pin_after_burst
    assert len(_group(b, group)["messages"]) == msg_count_before, _group(b, group)["messages"]
    steps["burst_15_silent_pins_and_post_msg"] = _group_message(a, b, group, "post-burst")

    # 6. Process restart on B: group/messages persist from disk, coordinates are never persisted
    # (nor replayed from A's gossip; only pinless check-ins may re-sync if a relay is in range).
    time.sleep(2)  # allow async conversation DB flush before SIGKILL
    b.force_stop()
    b.launch()
    b.cmd_ok("start")
    _group_wait(b, group, timeout_s=30, contains=ctrl)
    pins_after_restart = _crew_pins(b, group)
    if any("lat_micro" in p or "lon_micro" in p for p in pins_after_restart):
        raise MeshLabError(f"Coordinates survived restart or replayed via gossip: {pins_after_restart}")
    steps["memory_only_across_restart"] = True

    # 7. Removal clears pins on both A (retainMembers) and B (group forgotten).
    ensure_direct_link(a, b, id_a["peer_id"], id_b["peer_id"])
    a.cmd_ok("crew_send_pin", group=group, lat="0.000400", lon="0.000400", accuracy=5, battery=70, ttl=120, via_relays=False)
    _crew_wait(b, group, fingerprint=fp_a, lat_micro="400")
    b.cmd_ok("crew_send_pin", group=group, lat="-0.000400", lon="-0.000400", accuracy=5, battery=70, ttl=120, via_relays=False)
    _crew_wait(a, group, fingerprint=fp_b, lat_micro="-400")

    a.cmd_ok("group_remove", group=group, fingerprint=fp_b)
    _crew_wait(a, group, fingerprint=fp_b, absent=True)
    a.cmd_ok("group_send", group=group, content=f"after-crew-remove-{uuid.uuid4().hex[:8]}")
    _group_wait(b, group, absent=True)
    assert _crew_pins(b, group) == [], _crew_pins(b, group)
    steps["removal_clears_pins"] = True

    _assert_no_device_location_used(a, b)
    steps["zero_device_location_access"] = True
    return steps


# MARK: - session / identity churn scenarios

def _dm_roundtrip(a: Device, b: Device, id_a: str, id_b: str) -> dict:
    """Exchange DMs in both directions with content assertions."""
    token_ab = f"dm-{uuid.uuid4().hex[:8]}"
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(b.cmd_ok, "dm_recv", 60_000, peer=id_a, contains=token_ab)
        time.sleep(2)
        send = pool.submit(a.cmd_ok, "dm_send", 30_000, peer=id_b, content=f"hello b {token_ab}")
        recv_ab, send_ab = recv.result(), send.result()
    assert token_ab in recv_ab["content"], recv_ab

    token_ba = f"dm-{uuid.uuid4().hex[:8]}"
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(a.cmd_ok, "dm_recv", 60_000, peer=id_b, contains=token_ba)
        time.sleep(2)
        send = pool.submit(b.cmd_ok, "dm_send", 30_000, peer=id_a, content=f"hello a {token_ba}")
        recv_ba, send_ba = recv.result(), send.result()
    assert token_ba in recv_ba["content"], recv_ba
    return {"a_to_b": recv_ab, "b_to_a": recv_ba}


def wait_session_established(device: Device, peer_id: str, timeout_s: int = 90) -> dict:
    deadline = time.monotonic() + timeout_s
    last: dict = {}
    while time.monotonic() < deadline:
        last = device.cmd_ok("session", peer=peer_id)
        if last.get("established"):
            return last
        time.sleep(2)
    raise MeshLabError(
        f"[{device.alias}] session with {peer_id} not established within {timeout_s}s (last: {last})"
    )


def ensure_direct_link(a: Device, b: Device, id_a: str, id_b: str) -> None:
    """Wait for rediscovery, then force a direct GATT connection both ways.

    Backgrounded devices drop to POWER_SAVER duty cycles (1 s scan per 60 s), so
    passively waiting for the mesh to reform takes minutes. The explicit connect
    makes restart scenarios deterministic. The address↔peer mapping is learned from
    direct-link announces and can lag peer-list discovery after a restart, so the
    connect attempt is retried while the peer announces.
    """
    wait_for_peer(a, id_b, timeout_s=120)
    wait_for_peer(b, id_a, timeout_s=120)
    for device, peer, announcer in ((a, id_b, b), (b, id_a, a)):
        connected = False
        last: dict = {}
        for _attempt in range(4):
            last = device.cmd("connect", timeout_ms=45_000, peer=peer)
            if last.get("status") == "ok" and last.get("direct"):
                connected = True
                break
            # Already acceptable if the mesh formed a direct link on its own.
            peers = device.cmd_ok("peers").get("peers", [])
            match = next((p for p in peers if p.get("id") == peer), None)
            if match and match.get("direct"):
                connected = True
                break
            try:
                announcer.cmd_ok("announce")
            except MeshLabError:
                pass
            time.sleep(4)
        if not connected:
            raise MeshLabError(f"[{device.alias}] no direct link to {peer}: connect={last}")


def force_handshake(device: Device, peer_id: str, attempts: int = 5, per_attempt_s: int = 20) -> dict:
    """Retry explicit handshakes; inits can be lost while links settle."""
    last: dict = {}
    for _ in range(attempts):
        last = device.cmd("handshake", timeout_ms=per_attempt_s * 1000, peer=peer_id)
        if last.get("status") == "ok":
            return last
        time.sleep(2)
    raise MeshLabError(f"[{device.alias}] handshake with {peer_id} failed after {attempts} attempts (last: {last})")


def scenario_session_recovery(a: Device, b: Device) -> dict:
    """Process death on B: identity must persist, in-memory Noise sessions are lost.

    Expected recovery flow: A's DM sent with its stale session is dropped by B
    (B has no session and no kick path on pure decrypt failure); B's outgoing DM
    auto-triggers a fresh handshake; subsequent DMs must flow both ways.
    """
    id_a = whoami(a)["peer_id"]
    id_b = whoami(b)["peer_id"]
    a.cmd_ok("handshake", 60_000, peer=id_b)
    b.cmd_ok("handshake", 60_000, peer=id_a)
    baseline = _dm_roundtrip(a, b, id_a, id_b)

    b.force_stop()
    b.wake()
    b.launch()
    b.cmd_ok("start")
    b.cmd_ok("set_nickname", name="bob")
    id_b_after = whoami(b)["peer_id"]
    if id_b_after != id_b:
        raise MeshLabError(f"identity changed across process death: {id_b} -> {id_b_after}")

    wait_for_peer(a, id_b, timeout_s=120)
    wait_for_peer(b, id_a, timeout_s=120)
    ensure_direct_link(a, b, id_a, id_b)

    # A -> B with A's stale session: B lost its in-memory session; drop expected.
    a.cmd_ok("dm_send", 30_000, peer=id_b, content=f"stale-{uuid.uuid4().hex[:8]}")
    # B -> A: no session on B, sendPrivateMessage auto-fires the re-handshake.
    # The fire-and-forget handshake has no retry, so repeat the trigger, then
    # fall back to explicit handshake commands if the auto-path stays stuck.
    session_b: dict = {}
    for _attempt in range(3):
        b.cmd_ok("dm_send", 30_000, peer=id_a, content=f"trigger-{uuid.uuid4().hex[:8]}")
        try:
            session_b = wait_session_established(b, id_a, timeout_s=20)
            break
        except MeshLabError:
            continue
    if not session_b:
        force_handshake(b, id_a)
        session_b = wait_session_established(b, id_a, timeout_s=30)

    session_a = wait_session_established(a, id_b)
    recovered = _dm_roundtrip(a, b, id_a, id_b)
    return {
        "identity_preserved": True,
        "baseline": baseline,
        "session_a": session_a,
        "session_b": session_b,
        "recovered": recovered,
    }


def scenario_identity_reset(a: Device, b: Device) -> dict:
    """pm clear on B mid-session: new identity, rediscovery, fresh handshake and DMs."""
    id_a = whoami(a)["peer_id"]
    id_b_old = whoami(b)["peer_id"]
    a.cmd_ok("handshake", 60_000, peer=id_b_old)
    b.cmd_ok("handshake", 60_000, peer=id_a)
    _dm_roundtrip(a, b, id_a, id_b_old)

    b.clear_app_data()
    b.grant_permissions()
    b.wake()
    b.launch()
    b.cmd_ok("start")
    b.cmd_ok("set_nickname", name="bob")
    id_b_new = whoami(b)["peer_id"]
    if id_b_new == id_b_old:
        raise MeshLabError("identity survived pm clear")

    wait_for_peer(a, id_b_new, timeout_s=180)
    ensure_direct_link(a, b, id_a, id_b_new)
    force_handshake(a, id_b_new)
    force_handshake(b, id_a)
    recovered = _dm_roundtrip(a, b, id_a, id_b_new)

    # Inspect how A treats the dead peer's stale session (evidence, not an assertion).
    stale = a.cmd("session", peer=id_b_old)
    return {
        "old_peer_id": id_b_old,
        "new_peer_id": id_b_new,
        "identity_changed": True,
        "recovered": recovered,
        "stale_session_on_a": stale,
    }


def scenario_file_oversize(a: Device, b: Device, fixtures: dict[str, dict]) -> dict:
    """Oversized broadcast file must be rejected sender-side (> framed-file ceiling)."""
    fixture = fixtures["large_2m.bin"]
    remote = a.push_fixture(fixture["path"])
    send = a.cmd("file_send", timeout_ms=60_000, path=remote)
    rejected = send.get("status") == "error" and "rejected" in send.get("error", "")
    if not rejected:
        raise MeshLabError(f"expected sender-side rejection, got: {send}")
    # Receiver must not see any file appear.
    recv = b.cmd("file_recv", timeout_ms=15_000, name_contains="large_2m")
    if recv.get("status") == "ok":
        raise MeshLabError(f"receiver unexpectedly saved an oversized file: {recv}")
    return {"send": send, "receiver_saw_file": False}


def scenario_bridge_gateway(a: Device, b: Device) -> dict:
    """Validate Internet Gateway (0x01/0x02) and Mesh Bridge (0x03/0x04) over live BLE.

    Uses strictly synthetic geohash cell `u4pruy` and synthetic Nostr keys — never reads GPS.
    Phone A acts as the opted-in bridge/gateway; Phone B starts with bridge OFF (offline/passive
    mesh peer), verifies capability/cell discovery, gateway uplink & downlink, passive bridge
    downlink, peer-cell adoption, nearby-only protection, and clean disable teardown.
    """
    cell = "u4pruy"
    token = uuid.uuid4().hex[:8]
    a_id = a.cmd("whoami")["peer_id"]

    # 1. Enable bridge on A with synthetic cell; keep B disabled and wait for BLE announce discovery.
    b_off = b.cmd("bridge_set", enabled=False, cell="")
    a_on = a.cmd("bridge_set", enabled=True, cell=cell)
    if not a_on.get("enabled") or a_on.get("active_cell") != cell:
        raise MeshLabError(f"A failed to activate bridge with cell {cell}: {a_on}")

    a.cmd("announce")
    wait_peer = b.cmd(
        "bridge_wait_peer",
        cell=cell,
        require_gateway=True,
        require_bridge=True,
        timeout_ms=30_000,
    )
    if wait_peer.get("status") != "ok" or not wait_peer.get("matched"):
        raise MeshLabError(f"B did not observe A's GATEWAY/BRIDGE capability and TLV 0x06 cell: {wait_peer}")

    # 2. Gateway uplink (TO_GATEWAY 0x01): B (bridge OFF) -> A (gateway ON).
    a.cmd("bridge_select_channel", geohash=cell)
    b.cmd("bridge_select_channel", geohash=cell)
    gw_up_text = f"gw-up-{token}"
    a_before_up = a.cmd("bridge_state").get("gateway_uplinks_accepted", 0)
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        recv_a_fut = ex.submit(
            a.cmd, "channel_recv", channel=f"geo:{cell}", contains=gw_up_text, timeout_ms=30_000
        )
        time.sleep(0.5)
        send_up = b.cmd("gateway_uplink_send", peer=a_id, geohash=cell, content=gw_up_text)
        recv_a = recv_a_fut.result()
    if send_up.get("status") != "ok":
        raise MeshLabError(f"B gateway_uplink_send failed: {send_up}")
    if recv_a.get("status") != "ok":
        raise MeshLabError(f"A did not receive gateway uplink in geo:{cell}: {recv_a}")
    a_after_up = a.cmd("bridge_state").get("gateway_uplinks_accepted", 0)
    if a_after_up <= a_before_up:
        raise MeshLabError(f"A gateway_uplinks_accepted did not increment: {a_before_up} -> {a_after_up}")

    # 3. Gateway downlink (FROM_GATEWAY 0x02): A broadcasts -> B (bridge OFF, passive) receives.
    gw_down_text = f"gw-down-{token}"
    b_before_down = b.cmd("bridge_state").get("gateway_downlinks_received", 0)
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        recv_b_fut = ex.submit(
            b.cmd, "channel_recv", channel=f"geo:{cell}", contains=gw_down_text, timeout_ms=30_000
        )
        time.sleep(0.5)
        send_down = a.cmd("gateway_downlink_inject", geohash=cell, content=gw_down_text)
        recv_b = recv_b_fut.result()
    if send_down.get("status") != "ok":
        raise MeshLabError(f"A gateway_downlink_inject failed: {send_down}")
    if recv_b.get("status") != "ok":
        raise MeshLabError(f"B (bridge OFF) did not passively receive gateway downlink: {recv_b}")
    b_after_down = b.cmd("bridge_state").get("gateway_downlinks_received", 0)
    if b_after_down <= b_before_down:
        raise MeshLabError(f"B gateway_downlinks_received did not increment: {b_before_down} -> {b_after_down}")

    # 4. Bridge downlink (FROM_BRIDGE 0x04): A injects remote rendezvous -> B (bridge OFF) receives in #mesh.
    a.cmd("bridge_select_channel", geohash="")
    b.cmd("bridge_select_channel", geohash="")
    br_down_text = f"br-down-{token}"
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        recv_br_fut = ex.submit(
            b.cmd, "public_recv", contains=br_down_text, bridged=True, timeout_ms=30_000
        )
        time.sleep(0.5)
        inject_br = a.cmd(
            "bridge_downlink_inject", cell=cell, content=br_down_text, nickname="remote_lab"
        )
        recv_br = recv_br_fut.result()
    if inject_br.get("status") != "ok":
        raise MeshLabError(f"A bridge_downlink_inject failed: {inject_br}")
    if recv_br.get("status") != "ok" or not recv_br.get("is_bridged"):
        raise MeshLabError(f"B (bridge OFF) did not passively receive bridged #mesh message: {recv_br}")
    b_state_after_br = b.cmd("bridge_state")
    if not b_state_after_br.get("bridged_participants"):
        raise MeshLabError(f"B did not record bridged participant: {b_state_after_br}")

    # 5. Peer-cell adoption + TO_BRIDGE uplink (0x03) + nearby_only guard.
    b_adopt = b.cmd("bridge_set", enabled=True)
    if b_adopt.get("active_cell") != cell:
        raise MeshLabError(f"B did not adopt A's advertised TLV 0x06 cell {cell}: {b_adopt}")

    a_before_br_up = a.cmd("bridge_state").get("bridge_uplinks_accepted", 0)
    br_up_text = f"br-up-{token}"
    send_br_up = b.cmd("bridge_uplink_send", peer=a_id, cell=cell, content=br_up_text)
    if send_br_up.get("status") != "ok":
        raise MeshLabError(f"B bridge_uplink_send failed: {send_br_up}")
    deadline = time.time() + 15.0
    a_after_br_up = a_before_br_up
    while time.time() < deadline:
        a_after_br_up = a.cmd("bridge_state").get("bridge_uplinks_accepted", 0)
        if a_after_br_up > a_before_br_up:
            break
        time.sleep(0.5)
    if a_after_br_up <= a_before_br_up:
        raise MeshLabError(f"A did not accept B's TO_BRIDGE uplink: {a_before_br_up} -> {a_after_br_up}")

    # 6. Clean teardown: disable bridge on both devices.
    a_off = a.cmd("bridge_set", enabled=False, cell="")
    b_off2 = b.cmd("bridge_set", enabled=False, cell="")
    if a_off.get("enabled") or a_off.get("active_cell") is not None:
        raise MeshLabError(f"A failed clean bridge disable: {a_off}")
    if b_off2.get("enabled") or b_off2.get("active_cell") is not None:
        raise MeshLabError(f"B failed clean bridge disable: {b_off2}")

    return {
        "cell": cell,
        "peer_discovery": wait_peer.get("matched"),
        "gateway_uplink_event_id": send_up.get("event_id"),
        "gateway_downlink_event_id": send_down.get("event_id"),
        "bridge_downlink_sender": recv_br.get("sender"),
        "bridge_cell_adopted": b_adopt.get("active_cell"),
        "bridge_uplink_accepted_delta": a_after_br_up - a_before_br_up,
    }


def scenario_notices(a: Device, b: Device) -> dict:
    """Notices on the mesh board: live, days-old and in fragments through sync, deletion, restart."""
    token = uuid.uuid4().hex[:8]
    live, late = f"live {token}", f"late {token}"
    # As long as a notice can be, and random, so that compression cannot spare it the fragments.
    late_text = (late + " " + "".join(random.choices(string.ascii_letters + string.digits, k=512)))[:512]

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        recv = pool.submit(b.cmd_ok, "notice_wait", 60_000, contains=live)
        time.sleep(2)
        a.cmd_ok("notice_post", content=live, urgent=True)
        received = recv.result()["notices"][0]
    assert received["content"] == live and received["urgent"], received
    assert received["nickname"] == whoami(a)["nickname"], received

    # Posted three days ago, while B was away. Only sync can deliver it.
    b.force_stop()
    a.cmd_ok("notice_post", content=late_text, age_ms=3 * 86_400_000, lifetime_ms=7 * 86_400_000)
    b.launch()
    b.cmd_ok("start")
    started = time.monotonic()
    received = b.cmd_ok("notice_wait", 180_000, contains=late)["notices"][0]
    synced_after_s = round(time.monotonic() - started, 1)
    assert received["content"] == late_text, received
    b.cmd_ok("notice_wait", 5_000, contains=live)  # survived the restart

    a.cmd_ok("notice_delete", contains=live)
    b.cmd_ok("notice_wait", 90_000, contains=live, gone=True)

    # Deleted while B is away.
    b.force_stop()
    a.cmd_ok("notice_delete", contains=late)
    b.launch()
    b.cmd_ok("start")
    b.cmd_ok("notice_wait", 180_000, contains=late, gone=True)
    left = [n for d in (a, b) for n in d.cmd_ok("notice_list")["notices"] if token in n["content"]]
    assert not left, left
    return {"synced_after_s": synced_after_s}


SCENARIOS = {
    "dm": scenario_dm,
    "favorite_verification": scenario_favorite_verification,
    "broadcast": scenario_broadcast,
    "broadcast_spam": scenario_broadcast_spam,
    "ptt_dm": scenario_ptt_dm,
    "ptt_broadcast": scenario_ptt_broadcast,
    "ptt_group": scenario_ptt_group,
    "walkie_internet_fallback": scenario_walkie_internet_fallback,
    # Public broadcast transfers support up to 10,000 fragments / ~1 MiB framed file;
    # keep the default smoke fixture small for fast lab turnaround.
    "file": lambda a, b: scenario_file(
        a, b,
        make_fixtures(Path(tempfile.mkdtemp(prefix="meshlab-fixtures-")), names=["small_1k.bin"]),
    ),
    "file_oversize": lambda a, b: scenario_file_oversize(
        a, b, make_fixtures(Path(tempfile.mkdtemp(prefix="meshlab-fixtures-")), names=["large_2m.bin"])
    ),
    # Private media is hard-capped at 256 fragments (PrivateMediaTransfer), so only
    # the small fixture fits; larger sizes are expected to be rejected by the sender.
    "file_private": lambda a, b: scenario_file(
        a, b,
        make_fixtures(Path(tempfile.mkdtemp(prefix="meshlab-fixtures-")), names=["small_1k.bin"]),
        private=True,
    ),
    "media_private": scenario_private_media,
    "raw": scenario_raw,
    "session_recovery": scenario_session_recovery,
    "identity_reset": scenario_identity_reset,
    "group": scenario_group,
    "crew": scenario_crew,
    "notices": scenario_notices,
    "bridge_gateway": scenario_bridge_gateway,
}

# Scenarios supported when device B is a watch (file scenarios are receive-only: phone sends,
# the watch must receive with matching digests).
WATCH_SCENARIOS = [
    "dm",
    "favorite_verification",
    "broadcast",
    "broadcast_spam",
    "ptt_dm",
    "ptt_broadcast",
    "raw",
    "file",
    "file_private",
    "session_recovery",
    "identity_reset",
]


# Scenarios requiring live internet (Nostr relays + Blossom) on both lab phones; runnable
# explicitly via `scenario <name>` and excluded from offline `scenario all`.
INTERNET_REQUIRED_SCENARIOS = {
    "walkie_internet_fallback",
}


def run_scenario(name: str, a: Device, b: Device, out: Path | None) -> dict:
    started = time.time()
    evidence: dict[str, object] = {"scenario": name, "devices": [a.alias, b.alias]}
    try:
        supported = WATCH_SCENARIOS if isinstance(b, WatchDevice) else list(SCENARIOS)
        if name == "all":
            all_scenarios = (
                WATCH_SCENARIOS
                if isinstance(b, WatchDevice)
                else [n for n in SCENARIOS if n not in INTERNET_REQUIRED_SCENARIOS]
            )
            results = {}
            failures = []
            for n in all_scenarios:
                sub = run_scenario(n, a, b, out)
                results[n] = sub.get("results", {"error": sub.get("error", "unknown")})
                if sub["status"] != "pass":
                    failures.append(n)
            evidence["results"] = results
            if failures:
                raise MeshLabError(f"sub-scenarios failed: {', '.join(failures)}")
        elif name not in supported:
            raise MeshLabError(f"scenario '{name}' is not supported on device '{b.alias}'")
        else:
            evidence["results"] = SCENARIOS[name](a, b)
        evidence["status"] = "pass"
    except (MeshLabError, AssertionError) as error:
        evidence["status"] = "fail"
        evidence["error"] = str(error)
        evidence["logcat"] = {d.alias: d.logcat_dump() for d in (a, b)}
    evidence["duration_s"] = round(time.time() - started, 1)
    if out is not None:
        out.mkdir(parents=True, exist_ok=True)
        (out / f"{name}-evidence.json").write_text(json.dumps(evidence, indent=2, default=str))
    return evidence


# MARK: - CLI

def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)

    setup = commands.add_parser("setup", help="install, grant, launch, nickname, discover")
    setup.add_argument("--serial-a", required=True)
    setup.add_argument("--serial-b")
    setup.add_argument("--serial-watch", help="watch serial; used as device B (overrides --serial-b)")
    setup.add_argument("--apk", type=Path, default=None)
    setup.add_argument("--watch-apk", type=Path, default=None)
    setup.add_argument("--nickname-a", default="alice")
    setup.add_argument("--nickname-b", default="bob")

    scenario = commands.add_parser("scenario", help="run a test scenario on two devices")
    scenario.add_argument("name", choices=[*SCENARIOS.keys(), "all"])
    scenario.add_argument("--serial-a", required=True)
    scenario.add_argument("--serial-b")
    scenario.add_argument("--serial-watch", help="watch serial; used as device B (overrides --serial-b)")
    scenario.add_argument("--out", type=Path, default=None, help="evidence output directory")

    raw = commands.add_parser("cmd", help="send a raw test-hook command to one device")
    raw.add_argument("--serial", required=True)
    raw.add_argument("cmd")
    raw.add_argument("--extra", action="append", default=[], help="key=value string extra (repeatable)")
    raw.add_argument("--extra-int", action="append", default=[], help="key=value int extra (repeatable)")
    raw.add_argument("--timeout-ms", type=int, default=60_000)
    return parser


def _resolve_devices(args: argparse.Namespace) -> tuple[Device, Device]:
    """Device A is always the phone; device B is a watch when --serial-watch is given."""
    a = Device(args.serial_a, "alpha")
    if getattr(args, "serial_watch", None):
        return a, WatchDevice(args.serial_watch)
    if not getattr(args, "serial_b", None):
        raise MeshLabError("either --serial-b or --serial-watch is required")
    return a, Device(args.serial_b, "beta")


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        if args.command == "setup":
            a, b = _resolve_devices(args)
            nickname_b = "watch" if isinstance(b, WatchDevice) and args.nickname_b == "bob" else args.nickname_b
            setup_pair(
                a, b, args.apk, args.nickname_a, nickname_b,
                apk_b=args.watch_apk if isinstance(b, WatchDevice) else None,
            )
            print(json.dumps({"status": "ok", "step": "setup"}))
        elif args.command == "scenario":
            a, b = _resolve_devices(args)
            evidence = run_scenario(args.name, a, b, args.out)
            print(json.dumps(evidence, indent=2, default=str))
            return 0 if evidence["status"] == "pass" else 1
        elif args.command == "cmd":
            extras: dict[str, object] = {}
            extras: dict[str, object] = {}
            for item in args.extra:
                key, _, value = item.partition("=")
                extras[key] = value
            for item in args.extra_int:
                key, _, value = item.partition("=")
                extras[key] = int(value)
            result = Device(args.serial, "device").cmd(args.cmd, timeout_ms=args.timeout_ms, **extras)
            print(json.dumps(result, indent=2, default=str))
            return 0 if result.get("status") == "ok" else 1
        return 0
    except MeshLabError as error:
        print(f"mesh lab error: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
