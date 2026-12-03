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

Local source packages describe the working tree; a GitHub release packages the
exact selected commit. Uncommitted input is not a publishable tagged release.
The application ID and release certificate must remain unchanged for updates.
Version 0.19 uses `reader-library.db`; the former database is not imported.

## GitHub and native engines

[GitHub release workflow](build/CI_RU.md) selects existing tags, builds their
exact sources using the current controller, and separates verification from
publication. `publish=false` keeps artifacts in Actions. Repository secrets
supply the key; runner copies are temporary and removed after signing.

Native decoder details: [DjVu](build/DJVU_RU.md),
[images](build/IMAGES_RU.md), [Kindle](build/MOBI_RU.md).
Third-party sources and authoritative licenses are in `third_party/`; RAR
licensing restrictions are separate from ordinary GitHub build readiness.
