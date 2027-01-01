# 404reader

<p align="center"><img src="art/icon-512.png" width="96" height="96" alt="404reader app icon"></p>

**English** · [Русский](README_RU.md)

**1.1.0** · Android 8.0 or later (API 26).

An offline document and media reader for Android. Open books, scans, web archives, office documents and a whole folder of pictures or videos in one app. English and Russian interfaces are included; internet resources are disabled by default.

404reader began as a small viewer for saved websites: it opened HTML folders with their images, styles and local links, and let you read the source code. It gradually grew into a reader for books, documents, scans and comics.

## In this release

- Read RAR7 comics, including solid archives and mixed RAR5/RAR7 streams, with a built-in Apache-2.0 RAR decoder.
- RAR4/RAR5 page extraction is optimized; [comparative measurements](docs/rar/PERFORMANCE_RU.md) describe the tested archives and phone.
- Archive failures retain their actual category through page loading. Long error messages wrap within the visible page or thumbnail.
- Existing reading controls, format settings, folder operations and portable reading data carry forward into 1.0 without a library schema change.

[Changes in 1.1.0](docs/releases/1.1.0.md) · [Architecture](docs/ARCHITECTURE_RU.md)

## Screenshots

<p align="center">
  <img src="art/screenshots/reading.png" width="240" alt="Reading Flatland in EPUB format">
  <img src="art/screenshots/pdf-thumbnails.png" width="240" alt="PDF page thumbnails from Earth at Night">
  <img src="art/screenshots/bookmarks.png" width="240" alt="Books with place bookmarks">
</p>

EPUB reading · PDF page thumbnails · Bookmarks

Books shown: Edwin A. Abbott’s [Flatland](https://standardebooks.org/ebooks/edwin-a-abbott/flatland) and H. G. Wells’s [The Time Machine](https://standardebooks.org/ebooks/h-g-wells/the-time-machine), in Standard Ebooks editions; [Earth at Night](https://www.nasa.gov/ebooks/earth-at-night/) by NASA, with imagery credited in the book to NASA’s Earth Observatory and the International Space Station.

## Formats

| Category | Support |
| --- | --- |
| Offline websites | Saved site folders: HTML/XHTML pages with their images, CSS, JavaScript and local links between pages; MHT/MHTML web archives |
| Text and source | XML, SVG, CSS, JavaScript and JSON |
| PDF and scans | PDF with text search and offline English/Russian Fast/Best OCR; DjVu with an embedded text layer |
| Books | EPUB, FB2/FB2.ZIP, DRM-free MOBI/AZW3, CHM, Markdown and TXT |
| Offline encyclopedias | Single-file and split ZIM archives with stored, XZ or Zstandard content |
| Gallery | Images, animations and local videos from a folder, sorted naturally: 2 before 11 |
| Documents | DOCX, DOC, RTF, ODT and FODT |
| Comics | CBZ and CBR/RAR4/RAR5/RAR7, with pages extracted on demand |

Markdown tables, formulas, Mermaid diagrams and highlighted code work offline. Wide blocks open in a separate zoomable view. Word and OpenDocument files use mobile text reflow.

Open a local `.zim` from a folder or a file provider that supports random access. In **Tools → Find article**, type the start of a title or choose **Full text**. Each mode uses a separate index and shows up to 32 articles. If an index is missing, try the other mode, browse **Articles** or search the current page.

**Full text** needs a compatible Xapian Glass index stored uncompressed in the archive. Enter up to eight distinct words. All of them must match. The reader recognizes different apostrophes inside words and treats `C++` and `2.0` as single terms. Exact titles rank first, with matching case preferred. Title words and word frequency help rank the other results. Broad queries can give an incomplete list with approximate rankings. Add a word to narrow the search.

Titles appear first. When you pause scrolling in **Full text**, visible results can show a short excerpt with matching words highlighted. If the reader cannot find a match near the start of the article, the title stays on its own. Tap the title or excerpt to open the article.

Header arrows retrace links. History and bookmarks remember the article and scroll position.

For a **split ZIM**, keep all parts together with their original names (`Atlas.zimaa`, `Atlas.zimab`, …). Add the folder in 404reader and open **`Atlas.zimaa`** there. Android’s single-file picker grants access to just the selected part. The reader reads directly from the parts without creating a merged file.

On narrow screens, MediaWiki infoboxes fit the article width. Swipe sideways within wide tables, navigation boxes and fixed-size diagrams to see the rest.

The reader supports ZIM 5 and 6 with stored, XZ or Zstandard entries. A compressed cluster can expand to at most 16 MiB. Each HTML page or stylesheet is limited to 4 MiB, each supported image or font to 16 MiB. Scripts and external requests stay disabled. If a provider only offers a sequential stream, save the archive locally first.

If you store reading data in folders, copy the ZIM (all parts for a split archive) and its folder’s `.404reader` file into a new folder to transfer bookmarks and progress. Keep the filenames unchanged. See [cluster limits](third_party/zim-java/README.md#compressed-cluster-limits) and [measurements](third_party/zim-java/README.md#measurements).

## Sample documents

[Download the example pack](docs/examples/404reader-examples-1.zip) (6.7 MiB; [SHA-256](docs/examples/404reader-examples-1.zip.sha256)). Unzip it and add the extracted `404reader-examples` folder in the app, preserving its directory structure.

The pack includes mathematical articles in several book and office formats, PDF/DjVu spreads, CBZ/CBR comics, Markdown with formulas and diagrams, offline HTML/MHTML, images, animations, short videos and the PuTTY SSH manual. Instructions, per-file sources, licences and checksums are included. This is a compact collection for trying the reader; it does not cover every supported format.

## Reading

- Choose paged or continuous reading. Books can also join chapters into one scroll; chapter targets jump to their place in the text. Horizontal swipes turn pages in paged mode; the footer arrows follow the selected page, chapter or bookmark mode.
- Pinch to resize text or pages. After minimum text zoom, another pinch opens page thumbnails. One pinch visits one enabled layout step: reduced strips at 70%, 50% or 30% width in continuous image/page reading, or thumbnail grids with 2–5 columns. Double-tap scale presets are configured separately.
- Crop blank margins on all four sides of each page. Split spreads in half or detect the central fold/gutter automatically, and choose left-to-right or right-to-left reading independently. Uncertain pages stay whole; numbers retain the source page and half, such as `12L/120`.
- Use the selected page theme for text. Websites/CHM/ZIM can opt in; PDF/DjVu and images/comics each offer Off, B&W and All. Original pixels, OCR input, videos and animations are preserved.
- Search the document or restrict search to the current page/chapter. Matching text uses the theme accent. The source/page-text panel has its own search and a globally remembered line-wrap setting.
- Save place bookmarks and switch between Chapters and Bookmarks in the bottom sheet. Header back/forward follows deliberate jumps inside the current document. Android Back closes the current interface layer, then returns to the library list.
- Read fullscreen with a thin progress bar and page counter or percentage. The optional upper hint is off by default; choose its content, appearance and display time in Settings. Text selection and the auxiliary source/text panel are unavailable in fullscreen; code files remain readable as documents.
- Use Backlight and Full screen as document panel buttons or menu commands. Adjust reader-only brightness, optionally by a left-edge gesture, and set a reading screen timeout. Animations follow the Android animation scale and complete immediately when system animations are disabled.

## Library and media

Folders, bookmarks and history have quick title-bar filtering. Long-press files or subfolders for multiple selection. Rename files and folders, and move the selection to a destination in the folder tree. Folder moves require support from the filesystem or storage provider; folders cannot replace existing entries or move into their own descendants. Share and copy require a selection containing only files. File commands respect write permissions and report name conflicts. Device storage appears only with Android’s optional all-files permission.

Settings → Reading → Covers in lists controls covers in folders and Bookmarks. Small covers retain compact rows; large covers show document information and saved progress. Filenames remain visible in every mode.

Settings → Appearance offers Compact, Normal and With button labels navigation. App theme, Page theme and Format settings are separate entries. Format settings and the document’s View menu control the same preferences; Zoom configures double taps and pinch layouts independently.

Tap a format group heading to collapse or expand it; the state is remembered. Document panel buttons offers a checkbox, icon and label for each root command. Selected commands appear on the panel; others stay in the menu in a fixed order: bookmark, View, Tools, text/source, Backlight, Full screen. View and Tools move as complete submenus. Defaults are bookmark for text/books, text for PDF/DjVu, fullscreen for images/comics and video/animation, and source for HTML/CHM. Wrapping, search and chapter/bookmark navigation retain their existing controls.

Use **View → Auto-rotate content** or **Format settings** to change the same switch. PDF/DjVu, images/comics and animations/video each have their own switch. In mixed folders, View follows the current item. Matching controls use the same icons in both places. Content turns 90° clockwise when it fits the viewing area better; the original file stays unchanged. All three switches are off by default.

Each format group also offers Open external files in full screen. It chooses full screen or normal mode when Android or another app opens a file; opening from 404reader’s folders, history and bookmarks keeps its existing behaviour. The default is normal mode.

Only the centred gallery animation or video plays. Scrolling pauses video; tap its centre for play/pause and its surface to show controls. Seek at the lower edge. Autoplay videos and animations are independent. Continue playback advances through the folder; Loop repeats one clip or the sequence. Intermediate stills and animations have separate display intervals.

Folder-local `.404reader` files carry progress, bookmarks, history, document/gallery settings and saved OCR. Imports merge bookmarks and retain newer progress; applying a saved application profile is manual. Alternatively, Settings → Files and folders → Reading data storage keeps the data privately on the device and leaves document folders untouched. [Portable folder data](docs/PORTABLE_DATA.md) describes ownership, merging and limits.

## Installation and upgrade

Download published APKs from [GitHub Releases](https://github.com/kosatchev/404reader/releases), or build this source tree. Android 8.0 (API 26) or later is required. Install updates with the same application ID and signing certificate to retain the app’s private library.

Updating from 0.19.0–0.22.0 retains the `reader-library.db` library. The older `library.db` is not imported. Your document files are preserved. Keep `.404reader` beside its folder when transferring a library to another device; private on-device data is not transferred automatically.

## Network access

Open **Format settings → HTML, CHM and ZIM** to control **Internet access** and **Local network access** separately. Both are off by default. An update keeps your previous internet setting. Local network access stays off until you enable it on this device. A folder’s `.404reader` profile cannot turn it on.

For a home server such as `192.168.1.10` or `nas.local`, enable local network access. On Android 17 and later, also grant the [system permission](https://developer.android.com/privacy-and-security/local-network-permission) when prompted. The reader classifies addresses by the host in the URL, so a public domain name can require internet access even when it points to your home server. Saved files and ZIM articles work offline.

## Limitations

- DRM and fixed-layout EPUB, Kindle KFX and Print Replica are unsupported.
- HEIF and video codec support depends on Android and the device hardware.
- Office documents reflow; complex print layouts and some drawings may differ.
- Password-protected and multipart comic archives must be extracted separately.
- CBR supports RAR4/RAR5/RAR7 with a dictionary limit of 64 MiB; RAR13 containers, SFX and custom VM programs are unsupported.
- Separate OCR for DjVu, images and comics is not included.

## Build and feedback

Use JDK 21, the included Gradle wrapper and the provisioned Android SDK. Native engines require NDK 28.2.13676358 and CMake/Ninja.

```sh
python3 tools/build_release.py
```

[Build instructions](docs/BUILDING.md) · [Release workflow](.github/workflows/release.yml)

Report problems and suggestions through [GitHub Issues](https://github.com/kosatchev/404reader/issues) or Settings → About → Feedback, which opens an email to [Dmitry Kosatchev](mailto:kosatchev@yandex.com).

Project code is licensed under [Apache-2.0](LICENSE); see [NOTICE](NOTICE). Third-party components retain their own licenses.

RAR decoding uses a read-only [Java port of bitplane/rars](third_party/rars-java/README.md),
under Apache-2.0, with the upstream authorship and PPMd attribution preserved.
