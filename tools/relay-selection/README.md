# Relay selection vectors

`app/src/test/resources/contracts/relay-selection-v1/` contains synthetic CSV
files, literal expected URL lists, and shared address-validation cases.
`cases.tsv` records each selection case's directory, query latitude/longitude,
requested count and ordered result (`|` separated; `-` means an empty result).
`addresses.tsv` records raw directory addresses and their expected canonical
endpoint keys (`-` means rejected).

For accepted directory rows, selection sorts by great-circle distance from the
query coordinate, ascending, then by canonical endpoint key for equal computed
distances. It returns up to `max(count, 0)` URLs. These coordinate-based vectors
do not test geohash decoding or establish identical floating-point ordering for
arbitrary coordinates.

Run the Android production parser, address validator and selection helper
through the JVM suite:

```sh
./gradlew :app:testDebugUnitTest \
  --tests 'com.bitchat.android.nostr.RelaySelectionVectorTest' \
  --tests 'com.bitchat.android.nostr.RelayDirectoryAddressTest'
```

With Python 3 and Swift available, check the same cases against a local iOS
source checkout:

```sh
python3 tools/relay-selection/check_ios.py <ios-checkout>/bitchat/Nostr/GeoRelayDirectory.swift
```

The script reads `GeoRelayDirectory.swift` (and sibling
`NostrProtocol+MeshBridge.swift` when `NostrProtocol.isDisallowedRemoteHost` is
referenced) without modifying repository files or fetching from the network. It extracts
the validation policy, entry type, parser, address validator, remote-host guard,
coordinate-based selector and any referenced distance helper verbatim into a
temporary Swift wrapper, excluding unrelated application dependencies. Source
and extracted-declaration hashes identify the implementation checked. Missing
declarations, malformed or empty vector manifests, and compilation failures stop
the check. Source changes require checking that extraction still covers the
relevant dependencies.

Check the local runner’s input and extraction guards with:

```sh
python3 -m unittest discover -s tools/relay-selection -p 'test_*.py'
```

The fixtures cover identical-coordinate ties, reversed row order, lowercase
endpoint keys, default-port duplicates, a nondefault port, requested-count
limits, longitude-dependent order, latitude weighting, selection across the
dateline, and shared address/host rejection rules (schemes, paths, userinfo,
queries, fragments, ports, local/special-use hostnames, DNS label rules, IPv4,
non-global legacy hex/octal/short/integer IPv4, and IPv6 literals). Both implementations are
compared with literal expectations, rather than generating one client's expected
output from the other. The Android tests run with the unit suite; the Swift
check is an explicit local command and requires the separate source checkout.

The CSVs use reserved example hosts and invented coordinates. They are small,
accepted directories; both the Android and Swift parsers use a one-entry
minimum without a prior snapshot. These are selection and address-validation tests, not remote-download
admission tests. They do not require identical whole-file CSV rejection
semantics, exercise geohash decoding, or establish network delivery or
physical-device compatibility. Update expectations only after explaining the
intended policy change and checking affected clients.
