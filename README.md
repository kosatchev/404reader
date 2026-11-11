# 404reader 0.5.0

**English** · [Русский](README_RU.md)

An offline document reader for Android 8.0 and later.

Internet resources are disabled by default. The interface is available in English and Russian.

Version **0.5.0 (11)** — Ebooks.

## Features

- Read reflowable EPUB 2/3, FB2/FB2.ZIP, Markdown and TXT.
- Use chapters, contents, covers, images, footnotes and whole-book search.
- Adjust fonts, spacing and margins, with paged or continuous reading.

HTML, searchable PDFs with Fast/Best OCR, CHM, history and reading positions remain supported.

## Reading

- Search books and navigate through contents and chapters.
- Adjust the font, text size, spacing and margins.
- Use light or dark themes and paged or continuous reading.

## Limitations

DRM and fixed-layout EPUB are not supported.

## Build

Use JDK 21, the Android SDK and the Gradle wrapper included in this repository.

```sh
python3 tools/build_release.py
```

[Build instructions (Russian)](docs/BUILD_RU.md) · [Release notes (Russian)](docs/RELEASE_0.5.0_RU.md)

Project code is licensed under [Apache-2.0](LICENSE); see [NOTICE](NOTICE). Third-party components retain their own licenses.

[GitHub Actions builds (Russian)](docs/RELEASE_BUILD_RU.md).
