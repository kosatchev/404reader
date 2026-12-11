# Comic fixtures

The page images are original 404reader resources under Apache-2.0. Existing
CBZ/RAR4/RAR5 fixture generation is recorded in `provenance.json`.

`reader7.cbr`, `solid7.cbr`, `mixed57.cbr`, `compat7.cbr` and `fractional7.cbr`
are original RAR7 streams containing those same PNGs. They cover independent
members, solid history, mixed RAR5/RAR7 coding, the RAR5 compatibility flag,
fractional dictionaries and retained history when later dictionary requirements
decrease. Every member was independently extracted with UNRAR 7.00 and compared
byte for byte with the original PNG.

The generator is `tools/fixtures/create_rar7_fixtures.py`. Generate into a new
directory with an existing reference executable; it installs no tools:

```sh
python3 tools/fixtures/create_rar7_fixtures.py --unrar /usr/bin/unrar --output-dir /tmp/reader404-rar7-fixtures
```

Exact archive paths, payload hashes and reference identity are in
`third_party/rars-java/testdata/rar7-provenance.json`. The reference executable
is never included in source exports, APKs or runtime/build dependencies.

`mixed-images7.cbr` is an additional solid RAR7 fixture with eleven original
images from `testdata/images`: PNG, JPEG (including EXIF orientation), BMP,
WebP, GIF, animated WebP, APNG, TIFF, SVG and SVGZ. The same generator and
provenance manifest cover every member. It exercises archive extraction,
the application image decoders, animation lifetime and cache regeneration.

`password.cbz` is an original encrypted ZIP containing `pages/1.png` as `1.png`.
Its public, test-only password is `reader404-fixture`. The archive was produced
with the existing Info-ZIP program and independently extracted by 7-Zip; the
plaintext matches the original image. Exact hashes and tool identities are in
`encrypted-zip-provenance.json`. The app deliberately refuses password-protected
comics; this fixture verifies that diagnosis without confusing ordinary I/O paths.
