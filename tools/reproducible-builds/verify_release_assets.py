#!/usr/bin/env python3
"""Validate the complete public checksum inventory before trusting any assets."""

import hashlib
from pathlib import Path
import re
import sys

UNSIGNED = (
    "bitchat-android-arm64-unsigned.apk",
    "bitchat-android-armv7-unsigned.apk",
    "bitchat-android-release-unsigned.aab",
    "bitchat-android-universal-unsigned.apk",
    "bitchat-android-wear-release-unsigned.aab",
    "bitchat-android-wear-unsigned.apk",
    "bitchat-android-x86-unsigned.apk",
    "bitchat-android-x86_64-unsigned.apk",
)
SIGNED = (
    "bitchat-android-arm64.apk",
    "bitchat-android-universal.apk",
    "bitchat-android-wear.apk",
    "bitchat-android-x86_64.apk",
    "bitchat-android-play-upload.aab",
    "bitchat-android-wear-play-upload.aab",
)
UNSIGNED_BUILDINFO = "BUILDINFO.json"
PUBLIC_BUILDINFO = "BITCHAT_BUILDINFO.json"
UNSIGNED_MANIFEST = "BITCHAT_SHA256SUMS.unsigned"
PUBLIC_MANIFEST = "BITCHAT_SHA256SUMS"
EXPECTED = set(UNSIGNED + SIGNED + (PUBLIC_BUILDINFO, UNSIGNED_MANIFEST))
UNSIGNED_EXPECTED = set(UNSIGNED + (UNSIGNED_BUILDINFO,))


def sha256_file(path: Path) -> str:
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"release artifact missing or not a regular file: {path.name}")
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def parse_manifest(path: Path, expected: set[str]) -> dict[str, str]:
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"checksum manifest missing or not a regular file: {path.name}")
    entries = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        match = re.fullmatch(r"([0-9a-fA-F]{64}) [ *]([^\r\n]+)", line)
        if not match:
            raise ValueError("invalid checksum record")
        digest, name = match.groups()
        # A fixed inventory also rejects absolute paths, ../, and duplicates.
        if name not in expected or name in entries:
            raise ValueError("unexpected or duplicate checksum filename")
        entries[name] = digest.lower()
    return entries


def verify(directory: Path) -> None:
    entries = parse_manifest(directory / PUBLIC_MANIFEST, EXPECTED)
    unsigned_entries = parse_manifest(directory / UNSIGNED_MANIFEST, UNSIGNED_EXPECTED)
    if entries.keys() != EXPECTED:
        raise ValueError("checksum manifest must cover every release artifact")
    if unsigned_entries.keys() != UNSIGNED_EXPECTED:
        raise ValueError(
            "unsigned checksum manifest must cover every canonical unsigned artifact"
        )
    # prepare-github-release.sh renames BUILDINFO.json and SHA256SUMS.unsigned
    # to BITCHAT_* without modifying SHA256SUMS.unsigned so its CI attestation
    # remains valid. Cross-check every attested digest against the public manifest.
    if unsigned_entries[UNSIGNED_BUILDINFO] != entries[PUBLIC_BUILDINFO]:
        raise ValueError(f"unsigned checksum mismatch: {UNSIGNED_BUILDINFO}")
    for name in UNSIGNED:
        if unsigned_entries[name] != entries[name]:
            raise ValueError(f"unsigned checksum mismatch: {name}")
    packages = {name for name in entries if name.endswith((".apk", ".aab"))}
    on_disk = {
        path.name
        for path in directory.iterdir()
        if path.name.endswith((".apk", ".aab"))
    }
    if on_disk != packages:
        raise ValueError("release packages on disk do not match the checksum manifest")
    for name, expected in entries.items():
        if sha256_file(directory / name) != expected:
            raise ValueError(f"checksum mismatch: {name}")


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("usage: verify_release_assets.py RELEASE_DIR")
        verify(Path(sys.argv[1]))
    except (OSError, UnicodeError, ValueError) as error:
        print(f"error: release verification failed: {error}", file=sys.stderr)
        raise SystemExit(1)
