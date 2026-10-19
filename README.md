# 404reader 0.3

**English** · [Русский](README_RU.md)

An offline document reader for Android 8.0 and later.

Internet resources are disabled by default. The interface is available in English and Russian.

Version **0.3 (8)** — Offline PDF OCR.

- Open HTML/XHTML, MHT/MHTML, XML and SVG from selected folders.
- Follow local links and load images, CSS and JavaScript.
- Search pages and source code, with syntax highlighting and line numbers.
- Resume reading, bookmark documents, browse history and use light or dark themes.
- Read PDFs, search their text layer, and use the table of contents and links.
- Select and copy text, bookmark pages and save the reading position.
- Offline Fast and Best OCR in English and Russian, with search and copying of recognized text.
- Recognize a page or an entire document, with progress and cancellation.
- Zoom, crop all four margins separately for each page, and read in paged or continuous mode.
- Zoom out to a thumbnail grid; choose its size in the menu.

## Build

Use JDK 21, the Android SDK and the Gradle wrapper included in this repository.

```sh
python3 tools/build_release.py
```

[Build instructions (Russian)](docs/BUILD_RU.md) · [Release notes (Russian)](docs/RELEASE_0.3_RU.md)

Project code is licensed under [Apache-2.0](LICENSE); see [NOTICE](NOTICE). Third-party components retain their own licenses.

[GitHub Actions builds (Russian)](docs/RELEASE_BUILD_RU.md).
