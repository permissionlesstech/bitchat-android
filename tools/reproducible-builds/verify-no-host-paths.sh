#!/usr/bin/env bash

set -euo pipefail

ARTIFACT_DIR="${1:?usage: verify-no-host-paths.sh ARTIFACT_DIR}"
TEMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TEMP_DIR"' EXIT

archive_index=0
for artifact in "$ARTIFACT_DIR"/*.apk "$ARTIFACT_DIR"/*.aab; do
  [ -f "$artifact" ] || continue
  archive_index=$((archive_index + 1))
  archive_dir="$TEMP_DIR/$archive_index"
  mkdir -p "$archive_dir"
  if command -v unzip >/dev/null 2>&1; then
    unzip -qq "$artifact" 'lib/*/*.so' 'base/lib/*/*.so' -d "$archive_dir" 2>/dev/null || true
  elif command -v jar >/dev/null 2>&1; then
    (
      cd "$archive_dir"
      jar xf "$artifact"
    )
  else
    echo "error: unzip or jar is required to inspect release artifacts" >&2
    exit 1
  fi
done

while IFS= read -r -d '' library; do
  # cdk-kotlin and the JNA it loads through come prebuilt from Maven, and each names the machine
  # that built it. gradle/verification-metadata.xml pins those bytes: they are the same in every
  # build and say nothing about this host. Any other path in them is still an error.
  known=
  case "${library##*/}" in
    libcdk_ffi.so) known='s#/home/runner/##g' ;;
    libjnidispatch.so) known='s#/home/matthias/src/jnalib/##g' ;;
  esac
  # Counted, not `grep -q`: a grep that leaves at its first match ends `strings` with SIGPIPE,
  # and under pipefail a path found early was then read as no path found.
  if [ "$(strings "$library" | sed "$known" | grep -Ec '/Users/|/home/|[A-Za-z]:\\\\Users\\\\')" != 0 ]; then
    echo "error: host-specific path detected in a release artifact" >&2
    exit 1
  fi
done < <(find "$TEMP_DIR" -type f -name '*.so' -print0)

echo "Release artifacts contain no host-specific native paths."
