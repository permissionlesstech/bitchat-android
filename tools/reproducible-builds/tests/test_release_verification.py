import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

TOOLS = Path(__file__).resolve().parents[1]


class ReleaseVerificationTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.tools = self.repo / "tools/reproducible-builds"
        shutil.copytree(TOOLS, self.tools, ignore=shutil.ignore_patterns("__pycache__", "tests"))
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.assets = self.root / "assets"
        self.assets.mkdir()
        self.env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ["PATH"],
                        FIXTURE_ASSETS=str(self.assets), FIXTURE_CERT="a" * 64)
        (self.repo / "gradle.properties").write_text("BITCHAT_GITHUB_RELEASE_CERT_SHA256=" + "a" * 64 + "\n")
        self.env["ANDROID_SDK_ROOT"] = str(self.root / "sdk")
        version = next(line.split("=", 1)[1].strip('"') for line in
                       (self.tools / "TOOLCHAIN.env").read_text().splitlines()
                       if line.startswith("ANDROID_BUILD_TOOLS_VERSION="))
        signer = self.root / "sdk/build-tools" / version / "apksigner"
        signer.parent.mkdir(parents=True)
        self.executable(signer, '''#!/usr/bin/env python3
import os, sys
if os.environ.get("INVALID_SIGNATURE"):
    sys.exit(1)
print("Signer #1 certificate SHA-256 digest: " + os.environ["FIXTURE_CERT"])
if os.environ.get("EXTRA_SIGNER_CERT"):
    print("Signer #2 certificate SHA-256 digest: " + os.environ["EXTRA_SIGNER_CERT"])
''')
        self.executable(self.bin / "gh", '''#!/usr/bin/env python3
import os, pathlib, shutil, sys
args = sys.argv[1:]
if args[:2] == ["release", "download"]:
    dest = pathlib.Path(args[args.index("--dir") + 1])
    for path in pathlib.Path(os.environ["FIXTURE_ASSETS"]).iterdir():
        shutil.copy(path, dest / path.name)
elif args[:2] == ["attestation", "verify"]:
    required = ["--signer-workflow", "permissionlesstech/bitchat-android/.github/workflows/release.yml",
                "--source-ref", "refs/tags/v1.2.3", "--deny-self-hosted-runners"]
    if os.environ.get("UNTRUSTED_ATTESTATION") and all(item in args for item in required):
        sys.exit(1)
else:
    sys.exit(2)
''')
        self.populate_packages(self.assets)
        (self.assets / "BITCHAT_BUILDINFO.json").write_text('{"sourceCommit": "synthetic"}\n')
        self.write_unsigned_checksums()
        self.checksums()

    @staticmethod
    def executable(path, text):
        path.write_text(text)
        path.chmod(0o755)

    @staticmethod
    def archive(path, entries):
        with zipfile.ZipFile(path, "w") as archive:
            for name, data in entries:
                archive.writestr(name, data)

    @staticmethod
    def sha256(path):
        return hashlib.sha256(path.read_bytes()).hexdigest()

    def populate_packages(self, directory):
        for name in ["arm64", "armv7", "universal", "wear", "x86", "x86_64"]:
            self.archive(directory / f"bitchat-android-{name}-unsigned.apk", [("classes.dex", b"fixture")])
        for name in ["arm64", "universal", "wear", "x86_64"]:
            shutil.copy(directory / f"bitchat-android-{name}-unsigned.apk",
                        directory / f"bitchat-android-{name}.apk")
        for prefix in ["bitchat-android", "bitchat-android-wear"]:
            self.archive(directory / f"{prefix}-release-unsigned.aab", [("base/dex/classes.dex", b"fixture")])
            shutil.copy(directory / f"{prefix}-release-unsigned.aab", directory / f"{prefix}-play-upload.aab")

    def write_unsigned_checksums(self, directory=None, target_name="BITCHAT_SHA256SUMS.unsigned",
                                 buildinfo_disk_name="BITCHAT_BUILDINFO.json",
                                 buildinfo_manifest_name="BUILDINFO.json",
                                 omit=None, extra_lines=()):
        directory = directory or self.assets
        entries = []
        if buildinfo_manifest_name is not None and buildinfo_manifest_name != omit:
            entries.append((buildinfo_manifest_name, self.sha256(directory / buildinfo_disk_name)))
        for path in sorted(directory.iterdir()):
            if path.name.endswith(("-unsigned.apk", "-unsigned.aab")) and path.name != omit:
                entries.append((path.name, self.sha256(path)))
        entries.sort(key=lambda item: item[0])
        lines = [f"{digest}  {name}" for name, digest in entries]
        lines.extend(extra_lines)
        (directory / target_name).write_text("\n".join(lines) + "\n")

    def checksums(self, directory=None, target_name="BITCHAT_SHA256SUMS", omit=None):
        directory = directory or self.assets
        lines = []
        for path in sorted(directory.iterdir()):
            if path.name not in {target_name, omit}:
                lines.append(self.sha256(path) + "  " + path.name)
        (directory / target_name).write_text("\n".join(lines) + "\n")

    def verify(self, env=None):
        return subprocess.run([str(self.tools / "verify-github-release.sh"), "v1.2.3", "--no-rebuild"],
                              env=env or self.env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

    def verify_assets(self, directory=None):
        return subprocess.run([sys.executable, str(self.tools / "verify_release_assets.py"),
                               str(directory or self.assets)],
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

    def compare(self, first, second):
        return subprocess.run([str(self.tools / "compare-archive-payloads.sh"), str(first), str(second)],
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

    def test_complete_release_passes(self):
        result = self.verify()
        self.assertEqual(result.returncode, 0, result.stdout.decode())

    def test_prepare_github_release_output_passes_verification(self):
        staged = self.root / "staged-release"
        staged.mkdir()
        self.populate_packages(staged)
        (staged / "BUILDINFO.json").write_text('{"sourceCommit": "synthetic"}\n')
        self.write_unsigned_checksums(
            directory=staged,
            target_name="SHA256SUMS.unsigned",
            buildinfo_disk_name="BUILDINFO.json",
            buildinfo_manifest_name="BUILDINFO.json",
        )
        self.checksums(directory=staged, target_name="SHA256SUMS")

        prepare = subprocess.run([str(self.tools / "prepare-github-release.sh"), str(staged)],
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.assertEqual(prepare.returncode, 0, prepare.stdout.decode())
        self.assertIn("  BUILDINFO.json\n", (staged / "BITCHAT_SHA256SUMS.unsigned").read_text())
        self.assertIn("  BITCHAT_BUILDINFO.json\n", (staged / "BITCHAT_SHA256SUMS").read_text())

        env = dict(self.env, FIXTURE_ASSETS=str(staged))
        result = self.verify(env=env)
        self.assertEqual(result.returncode, 0, result.stdout.decode())

    def test_invalid_archives_fail_closed(self):
        a, b = self.root / "a.apk", self.root / "b.apk"
        a.write_bytes(b"not a ZIP")
        b.write_bytes(b"not a ZIP")
        self.assertNotEqual(self.compare(a, b).returncode, 0)
        self.assertNotEqual(self.compare(a, self.root / "missing.apk").returncode, 0)

    def test_literal_zip_names_compare_without_glob_or_line_interpretation(self):
        a, b = self.root / "a.apk", self.root / "b.apk"
        entries = [("assets/[x]", b"brackets"), ("assets/line\nbreak", b"newline")]
        self.archive(a, entries)
        self.archive(b, entries)
        result = self.compare(a, b)
        self.assertEqual(result.returncode, 0, result.stdout.decode())

    def test_nested_and_non_signature_meta_inf_files_are_payload(self):
        cases = [
            ("META-INF/data/payload.RSA", b"first", b"changed"),
            ("META-INF/com/android/build/gradle/app-metadata.properties", b"v1", b"v2"),
            ("META-INF/androidx.core_core.version", b"1.0.0", b"2.0.0"),
        ]
        for entry_name, before, after in cases:
            with self.subTest(entry_name=entry_name):
                a, b = self.root / "a.apk", self.root / "b.apk"
                self.archive(a, [("classes.dex", b"same"), (entry_name, before)])
                self.archive(b, [("classes.dex", b"same"), (entry_name, after)])
                self.assertNotEqual(self.compare(a, b).returncode, 0)

    def test_actual_jar_signing_metadata_is_excluded(self):
        a, b = self.root / "a.apk", self.root / "b.apk"
        self.archive(a, [("classes.dex", b"same")])
        self.archive(b, [("classes.dex", b"same"), ("META-INF/CERT.RSA", b"signature"),
                         ("META-INF/CERT.SF", b"digest"), ("META-INF/MANIFEST.MF", b"manifest")])
        self.assertEqual(self.compare(a, b).returncode, 0)

    def test_duplicate_zip_names_are_rejected(self):
        import warnings
        a = self.root / "a.apk"
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            self.archive(a, [("classes.dex", b"first"), ("classes.dex", b"second")])
        self.assertNotEqual(self.compare(a, a).returncode, 0)

    def test_tampered_buildinfo_is_rejected(self):
        (self.assets / "BITCHAT_BUILDINFO.json").write_text('{"sourceCommit": "tampered"}\n')
        # Rejected against BITCHAT_SHA256SUMS before re-checksumming.
        self.assertNotEqual(self.verify_assets().returncode, 0)
        # Still rejected even if BITCHAT_SHA256SUMS is rewritten to match the tampered file,
        # because BITCHAT_SHA256SUMS.unsigned binds BUILDINFO.json to its attested digest.
        self.checksums()
        self.assertNotEqual(self.verify_assets().returncode, 0)
        self.assertNotEqual(self.verify().returncode, 0)

    def test_unsigned_manifest_requires_canonical_buildinfo_entry(self):
        # Omitting BUILDINFO.json from BITCHAT_SHA256SUMS.unsigned must fail.
        self.write_unsigned_checksums(buildinfo_manifest_name=None)
        self.checksums()
        self.assertNotEqual(self.verify_assets().returncode, 0)

        # Listing the renamed public name instead of BUILDINFO.json must also fail.
        self.write_unsigned_checksums(buildinfo_manifest_name="BITCHAT_BUILDINFO.json")
        self.checksums()
        self.assertNotEqual(self.verify_assets().returncode, 0)

    def test_unsigned_manifest_rejects_duplicate_and_extra_entries(self):
        buildinfo_line = f"{self.sha256(self.assets / 'BITCHAT_BUILDINFO.json')}  BUILDINFO.json"
        signed_line = f"{self.sha256(self.assets / 'bitchat-android-universal.apk')}  bitchat-android-universal.apk"
        traversal_line = "0" * 64 + "  ../outside"
        for extra in [buildinfo_line, signed_line, traversal_line]:
            with self.subTest(extra=extra):
                self.write_unsigned_checksums(extra_lines=[extra])
                self.checksums()
                self.assertNotEqual(self.verify_assets().returncode, 0)

    def test_unsigned_package_digest_mismatch_between_manifests_is_rejected(self):
        self.archive(self.assets / "bitchat-android-universal-unsigned.apk", [("classes.dex", b"tampered")])
        shutil.copy(self.assets / "bitchat-android-universal-unsigned.apk",
                    self.assets / "bitchat-android-universal.apk")
        self.checksums()
        self.assertNotEqual(self.verify_assets().returncode, 0)

    def test_extra_package_on_disk_is_rejected(self):
        self.archive(self.assets / "bitchat-android-extra.apk", [("classes.dex", b"extra")])
        self.assertNotEqual(self.verify_assets().returncode, 0)

    def test_checksum_inventory_cannot_omit_signed_assets(self):
        self.checksums(omit="bitchat-android-universal.apk")
        self.assertNotEqual(self.verify().returncode, 0)

    def test_checksum_inventory_rejects_duplicate_and_traversing_paths(self):
        manifest = self.assets / "BITCHAT_SHA256SUMS"
        original = manifest.read_text()
        for extra in [original.splitlines()[0], "0" * 64 + "  ../outside"]:
            manifest.write_text(original + extra + "\n")
            self.assertNotEqual(self.verify_assets().returncode, 0)

    def test_checksum_inventory_rejects_unrenamed_buildinfo_filename(self):
        manifest = self.assets / "BITCHAT_SHA256SUMS"
        manifest.write_text(
            manifest.read_text().replace("  BITCHAT_BUILDINFO.json\n", "  BUILDINFO.json\n")
        )
        self.assertNotEqual(self.verify_assets().returncode, 0)

    def test_missing_signed_asset_is_rejected(self):
        (self.assets / "bitchat-android-universal.apk").unlink()
        self.checksums()
        self.assertNotEqual(self.verify().returncode, 0)

    def test_wrong_apk_signer_is_rejected(self):
        self.env["FIXTURE_CERT"] = "b" * 64
        self.assertNotEqual(self.verify().returncode, 0)

    def test_multiple_apk_signers_are_rejected(self):
        self.env["EXTRA_SIGNER_CERT"] = "b" * 64
        self.assertNotEqual(self.verify().returncode, 0)

    def test_invalid_apk_signature_is_rejected(self):
        self.env["INVALID_SIGNATURE"] = "1"
        self.assertNotEqual(self.verify().returncode, 0)

    def test_signed_apk_must_match_attested_payload(self):
        self.archive(self.assets / "bitchat-android-universal.apk", [("classes.dex", b"modified")])
        self.checksums()
        self.assertNotEqual(self.verify().returncode, 0)

    def test_signed_aab_must_match_attested_payload(self):
        self.archive(self.assets / "bitchat-android-play-upload.aab", [("base/dex/classes.dex", b"modified")])
        self.checksums()
        self.assertNotEqual(self.verify().returncode, 0)

    def test_host_paths_in_packaged_libraries_are_rejected(self):
        def check(library, text):
            directory = Path(tempfile.mkdtemp(dir=self.root))
            # A path at the very start of a large library: the case an early-exiting grep missed.
            self.archive(directory / "app.apk", [(f"lib/arm64-v8a/{library}", text + b"\0" + b"filler\0" * 400_000)])
            return subprocess.run([self.tools / "verify-no-host-paths.sh", directory], capture_output=True).returncode

        self.assertEqual(check("libcdk_ffi.so", b"/home/runner/.cargo/registry/src/lib.rs"), 0)
        self.assertNotEqual(check("libcdk_ffi.so", b"/home/alice/.cargo/registry/src/lib.rs"), 0)
        self.assertEqual(check("libjnidispatch.so", b"/home/matthias/src/jnalib/build/libjnidispatch.so"), 0)
        self.assertNotEqual(check("libarti_android.so", b"/home/runner/.cargo/registry/src/lib.rs"), 0)
        self.assertEqual(check("libarti_android.so", b"/workspace/src/lib.rs"), 0)

    def test_other_workflow_or_ref_attestation_is_rejected(self):
        self.env["UNTRUSTED_ATTESTATION"] = "1"
        self.assertNotEqual(self.verify().returncode, 0)


if __name__ == "__main__":
    unittest.main()
