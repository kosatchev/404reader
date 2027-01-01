# Building 404reader

[Русский](BUILDING_RU.md)

Use the checked-in Gradle wrapper with an installed JDK 21, Android SDK 37.1,
Build Tools 36.0.0, NDK 28.2.13676358 and CMake 3.22.1/Ninja. Tool versions are
pinned by the project; build commands do not install missing local tools.

Set `JAVA_HOME` and `ANDROID_HOME` (or `sdk.dir` in ignored `local.properties`).
The owner's shared tool installation can be selected with `DEV_TOOLS_HOME`;
`. tools/env.sh` loads its environment. Other hosts can supply their existing
SDK/JDK through the normal environment variables.

## Verification without a release key

```sh
python3 tools/build_release.py --checks-only --isolated-device-tests --low-memory
python3 -m unittest discover -s tools/tests
```

Add `--offline` when Gradle dependencies are already cached. The verification
plan compiles tests, runs JVM/Robolectric/Compose tests, runs debug/release lint,
and builds debug/AndroidTest APKs. Compilation, tests, lint and packaging use
separate Gradle processes to bound memory. QA uses `app.reader404.qa`.
Device tests require a connected, unlocked device and are run separately;
creating an AndroidTest APK does not execute them.

## Signed local bundle

Supply the existing key through `READER_SIGNING_STOREFILE`,
`READER_SIGNING_STOREPASSWORD`, `READER_SIGNING_KEYPASSWORD` and
`READER_SIGNING_KEYALIAS`. Keep keys/password files outside the source checkout;
never put values in commands, Git, logs or source archives.

The optional `READER_SECRETS_DIR` selects a project-only external directory;
`READER_SIGNING_PROPERTIES` selects an external Java properties file. The default
is `$DEV_SECRETS_HOME/404reader` (or `~/dev-secrets/404reader`).

```sh
python3 tools/build_release.py --offline --isolated-device-tests --low-memory
```

The ready bundle is `artifacts/<version>/`: signed APK, source ZIP, `build.json`,
public signature information and `SHA256SUMS`. QA APKs are in
`artifacts/qa/<version>/`; unit/lint/native checks are in
`artifacts/reports/<version>/`. Gradle intermediate outputs stay in `app/build/`.

To package only sources, without an SDK, reports or signing credentials:

```sh
python3 tools/package_sources.py
```

The standalone command packages the working tree. For a clean release build,
the local and GitHub builders archive the selected Git commit with ZIP timestamps
in UTC. The release workflow checks out the commit in a separate local clone
so that the Android Gradle plugin can embed its SHA in the APK. The builder
checks that revision against the selected commit. The native builds for MOBI,
DjVu and TIFF map source and NDK paths to stable names for ELF build IDs.
Only a committed snapshot can be published as a tagged release.
The application ID and release certificate must remain unchanged for updates.
Starting with 0.19.0, the app uses `reader-library.db`; the former database is not imported.

## GitHub and native engines

[GitHub release workflow](build/CI_RU.md) selects existing tags, builds their
exact sources using the current controller, and separates verification from
publication. `publish=false` keeps artifacts in Actions. Repository secrets
supply the key; runner copies are temporary and removed after signing.

Native decoder details: [DjVu](build/DJVU_RU.md),
[images](build/IMAGES_RU.md), [Kindle](build/MOBI_RU.md).
Third-party sources and authoritative licenses are in `third_party/`. The
RAR decoder is the Apache-2.0 Java port of rars; the whole application's
[F-Droid readiness](rar/FDROID_REVIEW_RU.md) is reviewed separately.

The [Java ZIM kernel](../third_party/zim-java/README.md) is a partial
Apache-2.0 port of dignifiedquire/zim. The independent JVM checks
`:app:checkRarKernel` and `:app:checkZimKernel` run before unit tests.
The kernel reads directories and extracts stored, XZ and Zstandard entries.
The adapted unzstd (Apache-2.0) and XZ for Java (0BSD) decoders build from
bundled sources.

To inspect ZIM support in a local unsigned release, run this after
`-PunsignedRelease=true :app:assembleRelease` from the project root.

```sh
python3 tools/checks/check_zim_package.py --apk app/build/outputs/apk/release/app-release-unsigned.apk
```

The same command accepts the debug app APK. Pass `--sdk "$ANDROID_HOME"` to
override `sdk.dir`. It checks DEX classes, MIME filters, license notices,
ZIM and Glass samples, and native library names, dependencies and symbols
for Xapian. The release verifier runs these checks and also verifies the
release signature. The standalone command checks contents only.

## Dependency repositories

Local build tools and GitHub Actions load the same checked-in
`tools/gradle/repositories.init.gradle` from the controller repository. It routes
Maven Central repositories (plugins, buildscript and application dependencies)
and Robolectric runtime downloads to
`https://maven-central.storage-download.googleapis.com/maven2`. Google Maven,
the Gradle Plugin Portal and project-specific repositories retain their own URLs.
Signing and memory profiles do not configure repository addresses.

For a direct Gradle invocation, pass the same profile explicitly:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebug -PisolatedDeviceTest=true
```

`-PandroidMavenCentralUrl=https://your-mirror.example/maven2` explicitly selects
a different HTTPS endpoint for both Gradle and Robolectric. Historical source
checkouts use the current controller's profile; the source snapshot is unchanged.
Gradle `--offline` requires cached Gradle dependencies; Robolectric's separate
runtime downloader also needs its dependencies available before running tests.

## Lint policy

`tools/gradle/lint-policy.init.gradle` is loaded by both local and CI build tools
from the current controller, including builds of historical sources.
`GradleDependency`, `NewerVersionAvailable` and `AndroidGradlePluginVersion` remain visible as informational
dependency-update notices and do not fail the build. Dependency versions stay
pinned. Other lint severities and the project's error policy are preserved.
This profile is separate from repository routing, signing and resource limits.

## Direct Gradle commands

The build uses Kotlin DSL. Public version, application ID and SDK inputs are in
`gradle.properties` (`app.*`); plugin/dependency versions are in
`gradle/libs.versions.toml`. Android behavior, signing, flavors and the small
export/metadata task block remain in `app/build.gradle.kts`. Edit these normal
files directly; no shared build plugin or external template is needed to build.

The `composeBom` entry in the version catalog aligns Compose UI, Foundation,
Material 3 and the Compose test libraries. Change that entry to update them
together. The Compose compiler plugin follows the Kotlin version.

The `constraints` block in `app/build.gradle.kts` sets minimum versions for
selected transitive dependencies. Gradle applies each constraint only when
the module is present. Use `:app:writeRuntimeDependencies` to see the resolved
release versions in `app/build/reports/runtime-dependencies.txt`.

Use the same repository/lint profiles for direct wrapper commands:

```sh
. tools/env.sh  # optional: the owner's existing dev-tools installation
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleRelease
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportRelease
```

| Task | Result |
| --- | --- |
| `:app:build` | All variants and their normal Gradle verification tasks |
| `:app:assembleDebug` / `:app:assembleRelease` | All APK variants of that build type in `app/build/outputs/apk/` |
| `:app:assemble<Flavor>Debug` / `:app:assemble<Flavor>Release` | One flavor and build type |
| `:app:exportDebug` / `:app:exportRelease` | Build and copy all APKs of that type into root `artifacts/` |
| `:app:export<Flavor>Debug` / `:app:export<Flavor>Release` | Build and copy one variant |
| `:app:writeBuildInfo` | `app/build/reports/build-info.json`, without compiling APKs |
| `:app:tasks --all` | List the actual tasks |

`assemble` is the quick APK command; `build` also runs the attached checks.
`export` depends on assembly, so a separate `assemble` command is unnecessary.
Gradle reuses unchanged outputs; do not run `clean` for ordinary repeated builds.
Signed release tasks require the existing external signing configuration. Gradle exports
APKs and any R8 mappings, while the controller adds sources, public signatures,
`build.json` and `SHA256SUMS`. Debug exports go to
`artifacts/debug/<version>/`; an isolated `.qa` package uses `artifacts/qa/<version>/`.
Release exports go to `artifacts/<version>/`. `-Papp.artifactsDir=/absolute/path`
selects another export root without moving Gradle's intermediate files.

`writeBuildInfo` records actual application/version/SDK values and variant task,
APK and mapping paths. The controller consumes this JSON instead of parsing
Kotlin DSL. The small public `app.*` inputs also let CI select an installed SDK
before Gradle starts. Neither file contains signing credentials.

### Unsigned release for F-Droid

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -PunsignedRelease=true :app:assembleRelease
```

This explicitly skips loading private signing parameters and produces
`app/build/outputs/apk/release/app-release-unsigned.apk`. The repository must sign
this APK before installation. Ordinary release commands retain their existing
signing requirements. The F-Droid recipe and dependency provenance are described
in [tools/fdroid/README.md](../tools/fdroid/README.md).

### All variants or one

404reader currently has one `debug` and one `release` variant, without flavors.
The common `all` command therefore builds one APK for each requested type:

```sh
python3 tools/release_ci.py debug --variant all
python3 tools/release_ci.py release --variant all
```

These controller commands build/export without publishing; run `checks` for the
verification gate, or use `tools/build_release.py` for the complete local gate.

`--variant all` is the default. A flavor or full Gradle variant name selects one
variant; its debug/release counterpart is used for the corresponding checks.
An unknown name fails rather than silently building everything. A subset bundle
uses `artifacts/<version>-<selection>/` (and the same suffix under `debug/` or
`qa/`), so it does not replace a complete bundle. The receipt names the selected
set. Historical tags without `writeBuildInfo` keep their original controller
contract and use `--variant all`.

GitHub's manual CI and Release forms expose the same `variant` input. Release tag
pushes select `all`; `publish=false` builds a verified bundle without publication.
Application/device tests are separate commands; building APKs does not run device
tests. Small-memory hosts can still use the documented controller to split
compilation, lint, R8 and packaging into bounded Gradle processes.
