#!/usr/bin/env python3
"""Check shared selection and address vectors using methods extracted from supplied iOS source files."""
import argparse
import hashlib
import math
from pathlib import Path
import re
import subprocess
import tempfile


def declaration(source, marker):
    # Match the declaration's own closing indentation, not nested closure braces.
    lines = source.splitlines(keepends=True)
    matches = [i for i, line in enumerate(lines) if line.strip().startswith(marker)]
    if len(matches) != 1:
        raise ValueError(f"Expected exactly one declaration: {marker}")
    start = matches[0]
    indent = re.match(r" *", lines[start]).group()
    for end in range(start + 1, len(lines)):
        if lines[end].rstrip() == indent + "}":
            return "".join(lines[start:end + 1])
    raise ValueError(f"Missing closing brace: {marker}")


def validate_cases(text):
    lines = [line for line in text.splitlines() if line.strip()]
    if not lines or lines[0] != "id\tcsv\tlatitude\tlongitude\tcount\texpected":
        raise ValueError("Invalid vector header")
    if len(lines) == 1:
        raise ValueError("No selection vectors")
    ids = set()
    for line in lines[1:]:
        f = line.split("\t")
        if len(f) != 6:
            raise ValueError("Invalid vector fields")
        if not f[0].strip() or f[0] in ids:
            raise ValueError("Invalid or duplicate vector ID")
        ids.add(f[0])
        if not re.fullmatch(r"[a-z0-9-]+\.csv", f[1]):
            raise ValueError("Invalid vector filename")
        lat, lon, count = float(f[2]), float(f[3]), int(f[4])
        if not (math.isfinite(lat) and -90 <= lat <= 90 and math.isfinite(lon) and -180 <= lon <= 180):
            raise ValueError("Invalid vector coordinates")
        if not -(2**31) <= count < 2**31:
            raise ValueError("Invalid vector count")
        if f[5] != "-" and not all(x.startswith("wss://") and len(x) > 6 for x in f[5].split("|")):
            raise ValueError("Invalid vector expectations")


def validate_addresses(text):
    lines = [line for line in text.splitlines() if line.strip()]
    if not lines or lines[0] != "id\tinput\texpected":
        raise ValueError("Invalid address vector header")
    if len(lines) == 1:
        raise ValueError("No address vectors")
    ids = set()
    for line in lines[1:]:
        f = line.split("\t")
        if len(f) != 3:
            raise ValueError("Invalid address vector fields")
        if not f[0].strip() or f[0] in ids:
            raise ValueError("Invalid or duplicate address vector ID")
        ids.add(f[0])
        if not f[1] or not f[2].strip():
            raise ValueError("Empty address vector input or expectation")


def build_swift_harness(source, bridge_source=None):
    required_markers = (
        "struct GeoRelayDirectoryValidationPolicy:", "struct Entry:",
        "nonisolated static func validatedEntries(",
        "nonisolated private static func validatedDirectoryAddress(",
        "func closestRelays(toLat",
    )
    parts = [declaration(source, marker) for marker in required_markers]
    extra_member_parts = []
    if "isAllowedHostLabelByte" in parts[3]:
        helper = declaration(source, "nonisolated private static func isAllowedHostLabelByte(")
        extra_member_parts.append(helper)
        parts.append(helper)
    nostr_protocol_block = ""
    if "NostrProtocol.isDisallowedRemoteHost" in parts[3]:
        if bridge_source is None:
            raise ValueError("GeoRelayDirectory references NostrProtocol.isDisallowedRemoteHost; missing NostrProtocol+MeshBridge.swift")
        bridge_parts = [declaration(bridge_source, "static func isDisallowedRemoteHost(")]
        optional_bridge_helpers = (
            ("isNonGlobalIPAddress(", "private static func isNonGlobalIPAddress("),
            ("parseLegacyIPv4(", "private static func parseLegacyIPv4("),
            ("isNonGlobalIPv4(", "private static func isNonGlobalIPv4("),
        )
        added_markers = set()
        changed = True
        while changed:
            changed = False
            for helper_name, marker in optional_bridge_helpers:
                if marker not in added_markers and any(helper_name in p for p in bridge_parts):
                    bridge_parts.append(declaration(bridge_source, marker))
                    added_markers.add(marker)
                    changed = True
        parts.extend(bridge_parts)
        nostr_protocol_block = "enum NostrProtocol {\n" + "\n".join(bridge_parts) + "\n}\n"
    haversine = ""
    if "haversineKm(" in parts[4]:
        haversine = declaration(source, "private func haversineKm(")
        parts.append(haversine)
    # Keep the selected declarations verbatim inside minimal wrapper types and stubs.
    swift = "import Foundation\n" + nostr_protocol_block + parts[0] + "\nstruct VectorDirectory {\n" + parts[1]
    swift += "var entries: [Entry]\nvar didCompleteLocalLoad = true\nfunc ensureLocalEntriesLoaded() {}\n"
    swift += "\n".join(parts[2:5] + extra_member_parts)
    swift += "\nstatic func checkDirectoryAddress(_ raw: String) -> String? { validatedDirectoryAddress(raw) }\n}\n" + haversine
    swift += r'''
let root = URL(fileURLWithPath: CommandLine.arguments[1])
let rawRows = try String(contentsOf: root.appendingPathComponent("cases.tsv"), encoding: .utf8)
let normalizedRows = rawRows.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
let nonEmptyRows = normalizedRows
    .split(separator: "\n", omittingEmptySubsequences: true)
    .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
guard nonEmptyRows.count > 1 else {
    fatalError("No selection vectors loaded")
}
var failures = 0
var count = 0
for row in nonEmptyRows.dropFirst() {
    let f = row.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
    guard f.count == 6, let lat = Double(f[2]), let lon = Double(f[3]), let n = Int(f[4]) else {
        fatalError("Malformed vector")
    }
    let data = try Data(contentsOf: root.appendingPathComponent(f[1]))
    guard let entries = VectorDirectory.validatedEntries(from: data, policy: .live, minimumEntries: 1) else {
        fatalError("Vector directory rejected: \(f[0])")
    }
    let expected = f[5] == "-" ? [] : f[5].split(separator: "|").map(String.init)
    let actual = VectorDirectory(entries: entries).closestRelays(toLat: lat, lon: lon, count: n)
    count += 1
    if actual != expected {
        failures += 1
        print("FAIL \(f[0]): expected \(expected), got \(actual)")
    }
}
guard count > 0 else {
    fatalError("Zero selection vectors executed")
}
print("\(count) selection vectors, \(failures) failures")

let addressesURL = root.appendingPathComponent("addresses.tsv")
let rawAddresses = try String(contentsOf: addressesURL, encoding: .utf8)
let normalizedAddresses = rawAddresses.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
let addressRows = normalizedAddresses
    .split(separator: "\n", omittingEmptySubsequences: true)
    .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
guard addressRows.count > 1 else {
    fatalError("No address vectors loaded")
}
var addressFailures = 0
var addressCount = 0
for row in addressRows.dropFirst() {
    let f = row.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
    guard f.count == 3 else {
        fatalError("Malformed address vector")
    }
    let actual = VectorDirectory.checkDirectoryAddress(f[1]) ?? "-"
    addressCount += 1
    if actual != f[2] {
        addressFailures += 1
        print("FAIL address \(f[0]): expected \(f[2]), got \(actual)")
    }
}
guard addressCount > 0 else {
    fatalError("Zero address vectors executed")
}
print("\(addressCount) address vectors, \(addressFailures) failures")
failures += addressFailures
exit(failures == 0 ? 0 : 1)
'''
    return swift, parts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ios_source", type=Path, help="Read-only GeoRelayDirectory.swift")
    parser.add_argument("--fixtures", type=Path, default=Path(__file__).resolve().parents[2] /
                        "app/src/test/resources/contracts/relay-selection-v1")
    args = parser.parse_args()
    validate_cases((args.fixtures / "cases.tsv").read_text(encoding="utf-8"))
    validate_addresses((args.fixtures / "addresses.tsv").read_text(encoding="utf-8"))
    source_bytes = args.ios_source.read_bytes()
    source = source_bytes.decode("utf-8")
    bridge_path = args.ios_source.parent / "NostrProtocol+MeshBridge.swift"
    bridge_bytes = bridge_path.read_bytes() if bridge_path.exists() else None
    bridge_source = bridge_bytes.decode("utf-8") if bridge_bytes is not None else None
    swift, parts = build_swift_harness(source, bridge_source=bridge_source)
    print("iOS source SHA256:", hashlib.sha256(source_bytes).hexdigest(), flush=True)
    if bridge_bytes is not None and "enum NostrProtocol {" in swift:
        print("iOS bridge SHA256:", hashlib.sha256(bridge_bytes).hexdigest(), flush=True)
    print("Extracted declarations SHA256:", hashlib.sha256("".join(parts).encode()).hexdigest(), flush=True)
    with tempfile.TemporaryDirectory(prefix="relay-vectors-") as tmp:
        path = Path(tmp)
        (path / "main.swift").write_text(swift, encoding="utf-8")
        subprocess.run(["swiftc", "-module-cache-path", str(path / "modules"), str(path / "main.swift"), "-o", str(path / "check")], check=True)
        result = subprocess.run([str(path / "check"), str(args.fixtures.resolve())])
    raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()
