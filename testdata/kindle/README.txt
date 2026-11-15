Independently authored MOBI7 cases: tools/create_kindle_fixtures.py.
reader/palmdoc: Russian, supplementary Unicode, image, filepos link, two sections.
cp1252: accented metadata/text. drm/fixed/broken/limit/offsets: rejected inputs.

decoded/*.epub are deterministic outputs of the actual native engine, created by
tools/verify_mobi_host.py from these files and vendored libmobi test samples.
They are used by Java tests; UI tests inject those verified converted bytes and
cannot establish Android JNI/WebView acceptance. Android scenarios use the actual
isolated service and JNI decoder; execution is reported separately.

Upstream samples: LGPL-3.0-or-later, Bartek Fabiszewski and contributors, see
third_party/libmobi/UPSTREAM.txt and COPYING. Embedded test font Kurier 0.995b:
Copyright 2005–2010 Janusz M. Nowacki; GUST Font License, see
third_party/libmobi/tests/GUST-FONT-LICENSE.txt and LPPL-1.3c.txt.
No Kindle fixtures or fonts are included in the release APK.
