#!/usr/bin/env bash
# Fails if a built native library needs more from the user's system than the official one of the same Skiko
# version: a newer glibc or libstdc++, or another shared library. Such a library doesn't load on some
# distributions where the official one does.
#   amethyst/check-native.sh <x64|arm64> [runtime jar]
set -euo pipefail
root="$(cd "$(dirname "$0")" && pwd)"
version="$("$root/version.sh" --skiko)"
arch="${1:?usage: check-native.sh <x64|arm64> [runtime jar]}"
jar="${2:-$root/build/jars/skiko-awt-runtime-linux-$arch.jar}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir "$work/ours" "$work/official"
path="org/jetbrains/skiko/skiko-awt-runtime-linux-$arch/$version/skiko-awt-runtime-linux-$arch-$version.jar"
# Maven Central, or Google's copy of it: Central turns some requests of shared machines away.
curl -fsSL --retry 2 -o "$work/official.jar" "https://repo1.maven.org/maven2/$path" 2>/dev/null ||
    curl -fsSL --retry 2 -o "$work/official.jar" "https://maven-central.storage-download.googleapis.com/maven2/$path"
lib="libskiko-linux-$arch.so"
unzip -q "$jar" "$lib" "$lib.sha256" -d "$work/ours"
unzip -q "$work/official.jar" "$lib" -d "$work/official"

needs() { # one line per requirement: "lib <soname>", and "GLIBC <highest version>" per versioned library
    readelf -d "$1" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/lib \1/p' | sort
    readelf -V "$1" | sed -n 's/.*Name: \([A-Z]*\)_\([0-9.]*\) .*/\1 \2/p' | sort -k1,1 -k2,2V |
        awk '{ highest[$1] = $2 } END { for (n in highest) print n, highest[n] }' | sort
}
needs "$work/ours/$lib" > "$work/ours.txt"
needs "$work/official/$lib" > "$work/official.txt"
[ -s "$work/official.txt" ] && [ -s "$work/ours.txt" ] || { echo "could not read the libraries' needs" >&2; exit 1; }

failed=0
while read -r name value; do
    if [ "$name" = lib ]; then
        grep -qx "lib $value" "$work/official.txt" || { echo "NEW LIBRARY: $value"; failed=1; }
        continue
    fi
    theirs="$(awk -v n="$name" '$1 == n { print $2 }' "$work/official.txt")"
    if [ -z "$theirs" ] || [ "$(printf '%s\n%s\n' "$theirs" "$value" | sort -V | tail -1)" != "$theirs" ]; then
        echo "TOO NEW: ${name}_$value (the official library stops at ${theirs:-none})"
        failed=1
    fi
done < "$work/ours.txt"

[ "$(sha256sum "$work/ours/$lib" | cut -d' ' -f1)" = "$(cut -c1-64 "$work/ours/$lib.sha256")" ] ||
    { echo "$lib.sha256 doesn't match the library"; failed=1; }
echo "linux-$arch needs:"; sed 's/^/    /' "$work/ours.txt"
exit "$failed"
