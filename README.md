# 404reader 0.7.0

**English** · [Русский](README_RU.md)

An offline document reader for Android 8.0 and later.

Internet resources are disabled by default. The interface is available in English and Russian.

Version **0.7.0 (13)** — DjVu.

## Features

- Read reflowable EPUB 2/3, FB2/FB2.ZIP, Markdown and TXT.
- Use chapters, contents, covers, images, footnotes and whole-book search.
- Adjust fonts, spacing and margins, with paged or continuous reading.
- Read DRM-free MOBI, KF8/AZW3, AZW and hybrid MOBI books.
- Use chapters, contents, images, search and saved positions in the shared book reader.
- Read DjVu files with embedded text, including search, selection, contents and links.
- Use the same page reader as PDF, including margin cropping, zoom, thumbnails, bookmarks and reading modes.

HTML, searchable PDFs with Fast/Best OCR, CHM, history and reading positions remain supported.

## Reading

- Search books and navigate through contents and chapters.
- Adjust the font, text size, spacing and margins.
- Use light or dark themes and paged or continuous reading.

## Limitations

DRM and fixed-layout EPUB are not supported.
Kindle KFX, Print Replica and DRM-protected books are not supported.

## Build

Use JDK 21, the Android SDK and the included Gradle wrapper. Native engines also require NDK r28c and CMake/Ninja.

```sh
python3 tools/build_release.py
```

[Build instructions (Russian)](docs/BUILD_RU.md) · [Release notes (Russian)](docs/RELEASE_0.7.0_RU.md)

Project code is licensed under [Apache-2.0](LICENSE); see [NOTICE](NOTICE). Third-party components retain their own licenses.

[GitHub Actions builds (Russian)](docs/RELEASE_BUILD_RU.md).
