import unittest
from check_ios import build_swift_harness, declaration, validate_addresses, validate_cases

HEADER = 'id\tcsv\tlatitude\tlongitude\tcount\texpected\n'
ROW = 'one\tties.csv\t0\t0\t1\twss://alpha.example\n'
ADDR_HEADER = 'id\tinput\texpected\n'
ADDR_ROW = 'bare\trelay.example\trelay.example\n'


class VectorInputTest(unittest.TestCase):
    def test_valid_manifest(self):
        validate_cases(HEADER + ROW)

    def test_empty_manifest_rejected(self):
        for text in ('', HEADER):
            with self.subTest(text=text), self.assertRaises(ValueError):
                validate_cases(text)

    def test_bad_header_and_duplicate_id_rejected(self):
        for text in ('wrong\n' + ROW, HEADER + ROW + ROW):
            with self.subTest(text=text), self.assertRaises(ValueError):
                validate_cases(text)

    def test_malformed_fields_rejected(self):
        for row in (ROW.replace('ties.csv', '../ties.csv'), ROW.replace('\t0\t0\t', '\tnan\t0\t'), ROW.replace('\t1\t', '\t2147483648\t'), ROW.replace('wss://alpha.example', '')):
            with self.subTest(row=row), self.assertRaises(ValueError):
                validate_cases(HEADER + row)

    def test_extraction_preserves_nested_declaration(self):
        text = 'struct Example {\n    func value() {\n        if true {\n        }\n    }\n}\n'
        self.assertEqual('    func value() {\n        if true {\n        }\n    }\n', declaration(text, 'func value('))

    def test_missing_duplicate_or_unclosed_declaration_rejected(self):
        for text in ('', 'struct X {\n}\nstruct X {\n}\n', 'struct X {\n'):
            with self.subTest(text=text), self.assertRaises(ValueError):
                declaration(text, 'struct X')

    def test_crlf_manifest_accepted(self):
        crlf = (HEADER + ROW).replace('\n', '\r\n')
        validate_cases(crlf)

    def test_valid_and_crlf_address_manifest_accepted(self):
        validate_addresses(ADDR_HEADER + ADDR_ROW)
        validate_addresses((ADDR_HEADER + ADDR_ROW).replace('\n', '\r\n'))

    def test_invalid_address_manifest_rejected(self):
        for text in ('', ADDR_HEADER, 'wrong\n' + ADDR_ROW, ADDR_HEADER + ADDR_ROW + ADDR_ROW, ADDR_HEADER + 'only\ttwo\n', ADDR_HEADER + 'id\t\t-\n'):
            with self.subTest(text=text), self.assertRaises(ValueError):
                validate_addresses(text)

    def test_bridge_host_guard_extraction_requires_bridge_source(self):
        geo_source = (
            'struct GeoRelayDirectoryValidationPolicy: Sendable {\n}\n'
            'struct Entry: Hashable {\n}\n'
            'nonisolated static func validatedEntries() {\n}\n'
            'nonisolated private static func validatedDirectoryAddress(_ rawValue: String) -> String? {\n'
            '    return NostrProtocol.isDisallowedRemoteHost(rawValue) ? nil : rawValue\n'
            '}\n'
            'func closestRelays(toLat lat: Double) -> [String] {\n    return []\n}\n'
        )
        bridge_source = (
            '    static func isDisallowedRemoteHost(_ rawHost: String) -> Bool {\n'
            '        return isNonGlobalIPAddress(rawHost)\n'
            '    }\n'
            '    private static func parseLegacyIPv4(_ host: String) -> UInt32? {\n'
            '        return nil\n'
            '    }\n'
            '    private static func isNonGlobalIPAddress(_ host: String) -> Bool {\n'
            '        if let v4 = parseLegacyIPv4(host) { return isNonGlobalIPv4(v4) }\n'
            '        return false\n'
            '    }\n'
            '    private static func isNonGlobalIPv4(_ ip: UInt32) -> Bool {\n'
            '        return ip == 0\n'
            '    }\n'
        )
        with self.assertRaises(ValueError):
            build_swift_harness(geo_source)
        swift, parts = build_swift_harness(geo_source, bridge_source=bridge_source)
        self.assertIn('enum NostrProtocol {', swift)
        self.assertIn('static func isDisallowedRemoteHost(', swift)
        self.assertIn('private static func isNonGlobalIPv4(', swift)
        self.assertIn('trimmingCharacters(in: .whitespaces).isEmpty', swift)
        self.assertEqual(9, len(parts))

    def test_whitespace_only_lines_ignored_in_manifests(self):
        validate_cases(HEADER + '   \n' + ROW + '\t\r\n')
        validate_addresses(ADDR_HEADER + '   \n' + ADDR_ROW + '\t\r\n')

    def test_missing_addresses_manifest_fails(self):
        import subprocess, sys, tempfile
        from pathlib import Path
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'cases.tsv').write_text(HEADER + ROW, encoding='utf-8')
            dummy_swift = root / 'GeoRelayDirectory.swift'
            dummy_swift.write_text('', encoding='utf-8')
            result = subprocess.run(
                [sys.executable, '-B', str(Path(__file__).with_name('check_ios.py')),
                 '--fixtures', str(root), str(dummy_swift)],
                capture_output=True, text=True
            )
            self.assertNotEqual(0, result.returncode)


if __name__ == '__main__':
    unittest.main()
