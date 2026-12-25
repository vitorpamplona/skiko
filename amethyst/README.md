# Amethyst's Skiko

Amethyst's Linux desktop packages run this fork: a Skiko release with a few patches ([CHANGES.md](CHANGES.md)).
Every other platform, and every other app, should use JetBrains'. The patches are on their way there, and the
fork goes away once a Skiko release that Compose uses has them.

One branch per Skiko version, named `amethyst-<version>`: the tag JetBrains released, our patches, and this
folder, in that order. `master` stays JetBrains'.

| File | What it does |
|---|---|
| `build.sh` | builds one architecture's jars into `build/jars`, in the old distribution of `docker/` |
| `check-native.sh` | fails if the library needs a newer glibc, or another library, than JetBrains' |
| `publish/` | publishes the jars as `com.vitorpamplona.skiko`, to a folder or through Magpie |
| `../.github/workflows/amethyst.yml` | all of it: a build on every push to an `amethyst-*` branch, a release on an `amethyst-v*` tag |

## Release

1. The repository needs GitHub Actions turned on (a fork starts with them off) and the secret `MAGPIE_BUNKER`,
   as the other `com.vitorpamplona` libraries have.
2. Tag the branch with the version that `amethyst/version.sh` prints, and push the tag:

   ```bash
   git tag amethyst-v0.156.1-1 && git push origin amethyst-v0.156.1-1
   ```

3. Approve the release in the signer. A published version can't be changed or published again, so raise
   `releaseNumber` in `publish/gradle.properties` with the next change.
4. In Amethyst, set `skikoFork` in `gradle/libs.versions.toml` to that version.

## Try a build in Amethyst first

```bash
amethyst/build.sh      # this machine's architecture
./gradlew -p amethyst/publish publishAllPublicationsToBuildRepoRepository
cd ../amethyst && ./gradlew -PskikoForkDir=../skiko/amethyst/build/repo :desktopApp:run
```

The second command publishes only the architectures that were built. The `maven-repo` artifact of a GitHub build
is the same folder with both.

## A new Skiko version

When Compose moves to a Skiko that lacks the patches, Amethyst's build stops and says so. Then:

1. `git checkout -b amethyst-<new> v<new>`, and cherry-pick this branch's commits after `v<old>`.
2. Update `publish/gradle.properties` (`releaseNumber` is 1 again) and `CHANGES.md`.
3. Run Skiko's own tests: `./gradlew -p skiko :awtTest`.
4. Release `amethyst-v<new>-1`.
