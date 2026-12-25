#!/usr/bin/env bash
# Builds the two jars for the Linux machine it runs on, into amethyst/build/jars. Run it inside of
# amethyst/docker (amethyst/build.sh does): a library linked on a newer distribution asks for a newer glibc.
set -euo pipefail
version="${1:?usage: build-native.sh <version, such as 0.156.1-1>}"
root="$(cd "$(dirname "$0")/.." && pwd)"
case "$(uname -m)" in
    x86_64) arch=x64; task=X64 ;;
    aarch64) arch=arm64; task=Arm64 ;;
    *) echo "unsupported machine: $(uname -m)" >&2; exit 1 ;;
esac

# deploy.release leaves out Skiko's test helpers, and the -SNAPSHOT it otherwise adds to the version.
# Skiko's build doesn't notice a changed C++ header, so the bindings always compile from scratch.
"$root/skiko/gradlew" -p "$root/skiko" --no-daemon --stacktrace ${SKIKO_GRADLE_ARGS:-} \
    "-Pdeploy.version=$version" -Pdeploy.release=true \
    ":cleanCompileJvmBindingsLinux$task" :awtJar ":skikoJvmRuntimeJarLinux$task"

jars="$root/amethyst/build/jars"
mkdir -p "$jars"
cp "$root/skiko/build/libs/skiko-awt-$version.jar" "$jars/skiko-awt.jar"
cp "$root/skiko/build/libs/skiko-$version-linux-$arch.jar" "$jars/skiko-awt-runtime-linux-$arch.jar"
ls -l "$jars"
