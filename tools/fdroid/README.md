# F-Droid build recipe

The recipe in [metadata/app.reader404.yml](metadata/app.reader404.yml) targets
v1.2.0 (version code 32) and retains the 1.0.0 and 1.1.0 builds. To test it in an
`fdroiddata` checkout, first make sure the target tag is available in the source repository.

```sh
cp tools/fdroid/metadata/app.reader404.yml /path/to/fdroiddata/metadata/
cd /path/to/fdroiddata
fdroid lint app.reader404
fdroid rewritemeta app.reader404
fdroid build --test --stop --scan-binary app.reader404:32
```

## App listing

The English and Russian app listings live in
[`fastlane/metadata/android/`](../../fastlane/metadata/android/), with a title,
short/full description, version-code changelog, icon and three screenshots in
each locale. Images are unmodified copies from `art/`; the existing screenshots
show the English interface. Their book/image credits are retained in both full
descriptions. Fastlane itself is not needed.

The recipe deliberately omits global `Summary` and `Description` fields so they
do not override the localized listing. F-Droid reads upstream metadata from the
release tag it knows. The published 1.0.0 tag predates these files. To submit that
version with the new listing, also copy the locale directories into fdroiddata
before running the checks above:

```sh
mkdir -p /path/to/fdroiddata/metadata/app.reader404
cp -R fastlane/metadata/android/. /path/to/fdroiddata/metadata/app.reader404/
```

For 1.1.0 and later releases containing the listing, use its upstream files and remove
the corresponding per-app locale copies from fdroiddata to avoid stale
overrides. The local source packager includes `fastlane/`; Git-based source
archives include it once committed. Existing release tags are unchanged.

## Build environment

Use the F-Droid build environment. The recipe's `sudo` commands provision JDK 21,
SDK 37.1, Build Tools 36.0.0 and CMake 3.22.1 on its disposable build server; the
`ndk` field selects 28.2.13676358. A local `fdroid build` skips those server
commands and requires the tools to be installed already. Local validation must
configure an installed Gradle 9.9.3. The recipe passes the repository and lint
profiles from `tools/gradle/` through `preassemble`, as required by
[BUILDING.md](../../docs/BUILDING.md).
Do not use `--on-server` on a development host.

F-Droid strips signing configuration before building. The first `prebuild`
command also removes the old inline signing assignment from 1.0.0, which cannot
be stripped automatically. The 1.1.0 recipe omits this step. Current sources support an explicit
`-PunsignedRelease=true` without loading private signing parameters.
They also disable AGP's dependency metadata in APK/AAB output. F-Droid's scanner
rejects the extra encrypted dependency block present in developer-signed 1.0.0
APKs; F-Droid's own unsigned build does not carry that block. The published
developer APK is not changed by this recipe.

The recipe removes the example ZIP, two FB2 test ZIPs and synthetic binary test
payloads through `scandelete`. They are not release assets. It does not use
`scanignore`, suppress dependency findings, change dependency versions or alter
the application ID. Native MOBI, DjVu and TIFF/JPEG libraries are built from the
vendored sources by the existing Gradle tasks.

Versions come from `gradle.properties` through `UpdateCheckData`; the tag filter
selects stable `vX.Y.Z` releases. `UpdateCheckName: Ignore` skips static package
name extraction from the Gradle property expression. F-Droid still verifies the
actual APK's package name and version after building.

The recipe leaves APK signing to F-Droid. Keeping the developer's signing
certificate instead requires a separate reproducible-build setup with
`Binaries` and `AllowedAPKSigningKeys`; this recipe makes no such claim.

## Dependency provenance

| Inputs | Sources and notices |
| --- | --- |
| Android/JVM libraries | Exact coordinates in `gradle/libs.versions.toml`; full resolved inventory from `:app:writeRuntimeDependencies`. Google Maven, Maven Central and the restricted Tesseract4Android group on JitPack are used. |
| RAR | Apache-2.0 Java port, pinned upstream commit, source hashes and PPMd attribution in `third_party/rars-java/UPSTREAM.txt` and `upstream-manifest.json`; `NOTICE_COMICS.txt`. |
| ZIM | Java port of dignifiedquire/zim and adapted unzstd decoder under Apache-2.0. XZ for Java decoder under 0BSD. See `third_party/zim-java/UPSTREAM.txt`, the three upstream manifests, `unzstd/NOTICE`, `xz-java/COPYING` and `NOTICE_ZIM.txt`. Tests use original data and embedded XZ and Zstandard streams. |
| CHM and RTF | Vendored source, license and `UPSTREAM.txt` in `third_party/jchmlib` and `third_party/rtfparserkit`; `NOTICE_CHM.txt` and `NOTICE_OFFICE.txt`. |
| MOBI, DjVu, TIFF/JPEG | Vendored `libmobi` (LGPL-3.0), `djvudec` (MIT), `libtiff` and `libjpeg-turbo`, with their own licenses; `NOTICE_MOBI.txt`, `NOTICE_DJVU.txt`, `NOTICE_IMAGES.txt`. |
| PDF, OCR and image AARs | Freely licensed Maven artifacts; `NOTICE_PDF.txt`, `NOTICE_OCR.txt`, `NOTICE_IMAGES.txt` and `third_party/image-notices/SOURCES.json` identify embedded native dependencies and their sources. Tesseract4Android 4.9.0's upstream LICENSE is Apache-2.0 even though its POM has no license field. |
| Markdown engines and fonts | Exact npm package versions, archive/asset hashes and font license in `app/src/main/assets/md/upstream.json`; `NOTICE_MARKDOWN.txt`. |
| OCR models | Exact upstream revisions, download URLs, lengths and hashes in `app/src/main/assets/ocr/models.json`; Apache-2.0 notice in `NOTICE_OCR.txt`. |

The original web-library sources corresponding to the packaged npm releases are
[KaTeX](https://github.com/KaTeX/KaTeX/tree/8000fbd4e29cca2c0cb1e88b745af3ed2f436b66),
[Mermaid](https://github.com/mermaid-js/mermaid/tree/49c1a1c7d1faa995b07cc7224543bd0d9a7a9e70)
and [highlight.js](https://github.com/highlightjs/highlight.js/tree/f7f7d3803bd898e37c017ffb881317f0cde04a70).
KaTeX and Mermaid use the npm `gitHead` revisions. The highlight.js source is
the upstream 11.12.0 tag; its CDN package's `gitHead` belongs to the distribution
repository and is not the source revision.

Verify the bundled web resources and models without downloads:

```sh
python3 tools/assets/fetch_markdown_assets.py --verify
python3 tools/assets/fetch_ocr_models.py --verify
```

The project license applies to original code. It does not replace third-party
licenses. License declarations and a clean scanner result do not establish
byte-for-byte reproducibility or acceptance by F-Droid reviewers. The listing
must be supplied from a release tag or the fdroiddata locale directories;
the public-development requirement and submission remain separate steps.

References: [inclusion policy](https://f-droid.org/en/docs/Inclusion_Policy/),
[build metadata](https://f-droid.org/en/docs/Build_Metadata_Reference/),
[reproducible builds](https://f-droid.org/en/docs/Reproducible_Builds/).
