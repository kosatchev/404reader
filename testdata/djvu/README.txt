Own fixtures: tools/create_djvu_fixtures.py, DjVuLibre 3.5.28 command-line encoders.
reader.djvu: three pages, JB2 bitonal, IW44 color, INFO rotation, TXTz, NAVM,
internal/external maparea links. No publisher documents used for these fixtures.
mono/color/rotated: standalone pages. broken/limit/indirect: rejected inputs.

cyrillic_simonovich_co2.djvu: 12-page Russian work by N. Ya. Simonovich (1905),
"Бесѣды по химiи. Руководство для учителей при производствѣ опытовъ съ углекислотой".
Source: https://archive.org/details/20200630_simonovich_uglekislota
Internet Archive metadata marks it Public Domain:
http://creativecommons.org/publicdomain/mark/1.0/
Downloaded test copy: matyushkin/djvu-rs, commit
4985820be4267e2cba07278180fb0046cf5b5b01, tests/corpus/cyrillic_simonovich_co2.djvu.
SHA-256: 596258ef4c283fc33be1e0f77a5778378a5a95220b09776d0fdd05d1744d14ad.
Provenance and source metadata: simonovich-provenance.json.
Contains shared Djbz/INCL and compressed TXTz, unlike the minimal own fixtures.

The actual C engine is tested against DjVuLibre pixels and text by
python3 tools/verify_djvu_host.py (also --sanitize for ASan/UBSan).
decoded/* are real native outputs used by Java tests through an injected transport.
They do not establish Android Binder/JNI acceptance, which is reported separately.
DjVuLibre is only a host-side test oracle/encoder; no GPL binaries or source are
linked into the app. These documents are included only in debug/test/source bundles,
not in the release APK.
