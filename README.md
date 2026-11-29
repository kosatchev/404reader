# 404reader 0.10.0

**English** · [Русский](README_RU.md)

An offline document reader for Android 8.0 and later.

Internet resources are disabled by default. The interface is available in English and Russian.

Version **0.10.0 (16)** — Word documents.

## In this release

- Read DOCX and DOC 97–2003, with text extraction for Word 6/95.
- Reflow text to the screen width, including headings, lists, tables, images, links and footnotes.

## Formats

| Category | Support |
| --- | --- |
| Web and text | HTML/XHTML, MHT/MHTML, XML, SVG, CSS, JavaScript and JSON |
| PDF and scans | PDFs with text search and English/Russian Fast/Best OCR; DjVu with an embedded text layer |
| Books | EPUB, FB2/FB2.ZIP, DRM-free MOBI/AZW3, CHM, Markdown and TXT |
| Gallery | Images, animations and local videos from a folder, with natural filename sorting |
| Documents | DOCX and DOC |

## Reading and controls

- Read in paged or continuous mode; zoom and crop margins on pages and images.
- Search, copy, browse history and resume from the saved reading position.
- Adjust text settings and choose light or dark themes.
- Copy, move and rename files where write permission is available.
- Large folders use bounded loading windows, queues and caches.

## Limitations

DRM and fixed-layout EPUB are not supported.
Kindle KFX, Print Replica and DRM-protected books are not supported.
HEIF and video codec support depend on Android and the device hardware.
Word documents use reflowable text; complex print layouts are not reproduced in full.

## Build

Use JDK 21, the Android SDK and the included Gradle wrapper. Native engines also require NDK r28c and CMake/Ninja.

```sh
python3 tools/build_release.py
```

[Build instructions (Russian)](docs/BUILD_RU.md) · [Release notes (Russian)](docs/RELEASE_0.10.0_RU.md)

Project code is licensed under [Apache-2.0](LICENSE); see [NOTICE](NOTICE). Third-party components retain their own licenses.

[GitHub Actions builds (Russian)](docs/RELEASE_BUILD_RU.md).
