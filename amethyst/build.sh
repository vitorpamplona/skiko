#!/usr/bin/env bash
# Builds the jars of one architecture in the old distribution: amethyst/build.sh <version> [amd64|arm64].
# The other architecture than the machine's works through QEMU, if installed, but takes far longer.
set -euo pipefail
version="${1:?usage: build.sh <version, such as 0.156.1-1> [amd64|arm64]}"
root="$(cd "$(dirname "$0")/.." && pwd)"
case "${2:-$(uname -m)}" in
    amd64 | x86_64) platform=amd64 ;;
    arm64 | aarch64) platform=arm64 ;;
    *) echo "unknown architecture: $2" >&2; exit 1 ;;
esac

image="skiko-amethyst-build:$platform"
# shellcheck disable=SC2086 # DOCKER_BUILD_ARGS and DOCKER_RUN_ARGS hold several arguments each.
docker build --platform "linux/$platform" ${DOCKER_BUILD_ARGS:-} -t "$image" "$root/amethyst/docker"
cache="${SKIKO_GRADLE_CACHE:-$HOME/.cache/skiko-amethyst/$platform}"
mkdir -p "$cache"
# shellcheck disable=SC2086
docker run --rm --platform "linux/$platform" ${DOCKER_RUN_ARGS:-} \
    -v "$root:/workspace" -v "$cache:/gradle" -e GRADLE_USER_HOME=/gradle -e SKIKO_GRADLE_ARGS \
    -w /workspace "$image" amethyst/build-native.sh "$version"
