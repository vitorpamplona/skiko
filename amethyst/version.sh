#!/usr/bin/env bash
# Prints "skiko=<version>" and "release=<version>" for GitHub Actions. The release is the tag's
# (amethyst-v0.156.1-1 is 0.156.1-1), and <skiko>-SNAPSHOT for a build of a branch.
set -euo pipefail
cd "$(dirname "$0")"
skiko="$(sed -n 's/^skikoVersion=//p' publish/gradle.properties)"
release="$skiko-SNAPSHOT"
if [ "${GITHUB_REF_TYPE:-}" = tag ]; then
    release="${GITHUB_REF_NAME#amethyst-v}"
    [[ "$release" =~ ^"$skiko"-[1-9][0-9]*$ ]] ||
        { echo "The tag must be amethyst-v$skiko-<number>, not $GITHUB_REF_NAME" >&2; exit 1; }
fi
echo "skiko=$skiko"
echo "release=$release"
