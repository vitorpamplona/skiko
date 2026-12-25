#!/usr/bin/env bash
# Prints the version this branch builds, such as 0.156.1-1, or with --skiko the Skiko version it is based on.
# In GitHub Actions on a tag, fails unless the tag is amethyst-v<version>.
set -euo pipefail
properties="$(dirname "$0")/publish/gradle.properties"
skiko="$(sed -n 's/^skikoVersion=//p' "$properties")"
version="$skiko-$(sed -n 's/^releaseNumber=//p' "$properties")"
if [ "${GITHUB_REF_TYPE:-}" = tag ] && [ "$GITHUB_REF_NAME" != "amethyst-v$version" ]; then
    echo "The tag is $GITHUB_REF_NAME, but this branch builds $version (amethyst/publish/gradle.properties)" >&2
    exit 1
fi
if [ "${1:-}" = --skiko ]; then echo "$skiko"; else echo "$version"; fi
