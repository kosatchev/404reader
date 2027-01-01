# Java ZIM reader

This is a partial, read-only Java port of
[dignifiedquire/zim 0.5.0](https://github.com/dignifiedquire/zim/tree/82b897e479254601efdabc0f37c1cb9e7e20f7d3)
for 404reader. The port uses the [Apache-2.0](LICENSE) option.
[Provenance](UPSTREAM.txt) and [input hashes](upstream-manifest.json) identify the
upstream files used here. The project implements the Java port independently of
the upstream maintainers.

The Android app compiles only `src/`. The Zstandard block decoder in
`src/com/qyntrax/unzstd` is adapted from [unzstd](https://github.com/mbobiosio/unzstd/tree/8d93c306e8a988b1c7f57fe13e3e2ec3dfa24e9c)
under [Apache-2.0](unzstd/LICENSE). Its [notice](unzstd/NOTICE) and
[input hashes](unzstd/upstream-manifest.json) are included. Plain byte
array operations keep the decoder compatible with the Android API 26 target.
The XZ decoder in `src/org/tukaani/xz` is a subset of
[XZ for Java 1.13](https://github.com/tukaani-project/xz-java/tree/bc0fcfb55849fe9c2032d8884593e38cf8fe89c2)
under [0BSD](xz-java/COPYING). The [input hashes](xz-java/upstream-manifest.json)
cover the original decoder sources. Two files were adapted for on-demand
dictionary growth, cancellation and block limits.
The reader has no Android, JNI, Rust or external Java dependencies.
404reader integrates the reader through its Kotlin Android adapter.

## Current contract

```java
try (ZimArchive archive = ZimArchive.open(file)) {
    ZimEntry page = archive.mainPage().orElseThrow(IOException::new);
    archive.extract(page.index(), output, 8L * 1024 * 1024);
}
```

The example accepts stored, XZ and Zstandard pages. The caller chooses the byte limit,
owns the output stream and discards partial output on failure or cancellation.

- Provide a stable file or a read-only, seekable `FileChannel` and a
  cancellation callback. For a slice of a file use
  `openRange(channel, start, length, canceled)`. All archive offsets are
  relative to that slice. Opening transfers ownership of the channel even
  on failure. Positional reads leave its cursor alone. Close the archive
  when finished. No file is created from an archive path.
- Opening reads the 80-byte header and a bounded MIME list. Directory and
  cluster pointers are read on demand. Opening checks the checksum position.
  `storedChecksum()` returns the 16 trailer bytes. Only `verifyChecksum(stopped)`
  scans the entire range to check the format's MD5 digest. Cancel this scan
  via the callback to keep the shared channel open. `bytesRead()` counts
  bytes returned by the channel, including repeated reads.
- `entry(index)` reads one directory record. `find(namespace, path)` searches
  for an exact, case-sensitive decoded path in unsigned UTF-8 byte order.
  Pass the namespace separately, e.g. `find('C', "main.html")`. Empty titles
  fall back to the path. `mainPage()` prefers the well-known W entry and
  falls back to the header. `resolve(index)` follows up to 50 redirects.
- `titles()` returns an optional `ZimTitles` view that borrows the open
  archive. It prefers a directly readable `X/listing/titleOrdered/v1`,
  then v0, then the legacy header pointer. Empty or non-seekable lists
  are skipped. The view reads individual 32-bit pointers on demand.
  `prefix(text, limit, canceled)` performs a binary search in the content
  namespace using the original unsigned UTF-8 order. The prefix is
  case-sensitive and limited to 1024 UTF-16 units. Limits range from
  1 to 64 entries. Redirects retain their own titles. Resolve the target
  before displaying it. An invalid pointer fails only the current lookup.
- The reader fetches the next path pointer alongside the current one when
  available. For packed records, their distance can shrink the initial
  512-byte read. A short read window grows if the strings or parameters
  do not fit. Records can appear in any physical order.
- MIME list and directory record size are each limited to 64 KiB.
  `extract` follows redirects and streams a stored blob in blocks of up to
  32 KiB. It checks the requested offset pair, including extended 64-bit
  offsets in v6. Unrelated records and blobs are not scanned.
- `openBlob(index, maxBytes)` follows redirects and returns a closeable
  `ZimBlob` input stream with its own cursor and a known length. Stored
  payloads are read on demand. Compressed blobs retain a read-only view of
  their decoded cluster. Each read returns at most 64 KiB. Close each
  stream before closing the archive. Callers must bound the number of
  open streams and their combined `retainedBytes()`.
- For XZ (codec 4), `ZimXz` reads one [XZ stream](https://tukaani.org/xz/xz-file-format.txt)
  up to its footer, checking block integrity fields when present and
  validating the index and footer. It supports LZMA2, Delta and BCJ filters.
- For Zstandard (codec 5), `ZimZstd` reads one [RFC 8878 frame](https://www.rfc-editor.org/rfc/rfc8878#section-3.1.1)
  within the cluster boundary. It checks the optional content size and checksum.
- For either compression method, the cluster reader verifies the entire
  offset table and final sentinel before the first write. The caller's byte
  limit applies to the requested blob. The cluster has separate limits.
- Invalid records, resource limits and unsupported features produce
  `ZimException` with a stable reason. Cancellation uses `CancellationException`.
  Underlying I/O errors propagate. External dictionaries, concatenated
  streams or frames and retired record types are unsupported.

## Full-text search

`archive.fullText()` borrows the stored `X/fulltext/xapian` blob. A missing
index, a compressed cluster or an unsupported database format returns an
empty optional. Malformed structures can raise `ZimException` during lookup.
The title table, the article list and the current page remain independent.

```java
var index = archive.fullText();
if (index.isPresent()) {
    for (ZimEntry hit : index.get().search("climate change", 32, canceled)) {
        ZimEntry article = hit.isRedirect() ? archive.resolve(hit.index()) : hit;
        // Check the article path and MIME type before displaying it.
    }
}
```

The Java reader supports single-file [Glass databases](https://xapian.org/docs/admin_notes.html)
with format identifier `0x046e`, 2–16 KiB power-of-two blocks and up to five
tree levels. It reads the postlist and docdata trees directly, including
continuation blocks, multi-component values and raw DEFLATE document paths.
The path must use the archive's content namespace (`C/` or `A/`). Document IDs
and ZIM directory positions are independent. There is no JNI dependency.

Full-text queries accept up to 128 UTF-16 units and eight distinct terms. Words can
contain an apostrophe, a decimal point or comma between digits, or a suffix
of up to three plus or number signs, as in `C++` and `C#`. A quote between
two numbers separates them. The reader folds case and accents before
applying Russian or English stemming according to the index language.
Other languages use the normalized word.

Each term has up to two index keys. Straight, curly (U+2019) and modifier
letter (U+02BC) apostrophes inside words share one term. A lookup can merge
the ASCII and U+02BC posting lists. For Russian words with `й`, folding
before and after stemming can yield different keys, for example `вводны`
and `вводн`. Both can match. When both rules apply, apostrophe variants
take priority. The reader merges the lists in document order and adds
occurrences for equal IDs. It estimates document frequency by adding the
list frequencies, which can count a shared document twice.

The full-text index must match every required term. The caller
can request 1–64 results. The app requests 33 candidates to show up to 32
distinct HTML articles and indicate when there are more. Phrase syntax
is unsupported. Index builders can differ in how they tokenize
text, handle accents and stem words.

The reader opens posting lists in a consistent order by primary term so
that permuting the same terms does not change the initial page reads.
It intersects the lists starting with the rarest term and retains the
64 highest scores seen. A term with document frequency `df`
in an index of `N` documents has weight `1 + ln((max(N, df) + 1) / (df + 1))`.
Its contribution to a document with `f` occurrences is `weight * f / (f + 2)`.
Only the retained IDs need path lookups. Each article gets a title bonus
equal to the sum of weights of matching terms divided by one plus the
number of other distinct title terms. This step considers up to 16 distinct
terms in the first 256 UTF-16 units of the title. Among retained candidates,
a whole title matching the query after NFC normalization ranks first,
followed by whole titles differing only in case. Smaller document IDs
break score ties.

If the scan omits candidates and the retained titles lack an exact match,
the optional title list can supply one whole title, including a redirect,
ahead of the ranked results. This lookup uses the same case and Unicode
variants as title search. A prefix alone is insufficient. A missing or
malformed title list leaves the full-text results available.

Each query owns a 12-block cache and a tree path per cursor. Each value has
a 64 KiB limit before and after decompression, with up to 64 components.
A cursor allocates its decompression buffer on the first compressed value
and reuses it. The caller consumes the value before advancing that cursor.
A query can load up to 1,024 blocks, follow 4,096 posting continuations per
index key and compare 262,144 candidates. Once the queue fills, scanning can
stop at the comparison limit or to reserve blocks for path lookups. Broad
queries therefore have approximate rankings. Other budget overruns report
a limit. Directory lookups share up to 256 records per query, each with
at most 512 UTF-16 units of path and title combined. Traversal, scoring and
result mapping check for cancellation. No temporary database is required.

In a JVM run with a 32 MiB heap, 3,164 queries on ten single-file archives
and their five-part copies returned identical ranked paths and byte counts
across layouts. The target article ranked first for 289 of 289 titles in
the original sample and 1,553 of 1,570 additional titles. Twelve of the
remaining targets used paths as titles and five shared a title with
another article.

Across the 3,164 queries, using adjacent pointers and opening posting
lists in a fixed order reduced bytes read from 828,936,112 to 617,768,307
with identical ranked results. The 843 queries returning 33 candidates
used 30.4% fewer bytes. Thirteen queries read up to one extra 8 KiB block
when the order of the initial lookups changed. On the original 1,169
queries, median read volume fell from 199,328 to 132,820 bytes. These
figures measure logical archive reads for the tested indexes and queries.

### Highlighted excerpts

`searchWithLanguage` returns the ranked entries and index language in one
pass. The initial result list requires no article decompression. Given
plain body text, `ZimSnippet.find` applies the query's word boundaries,
stemming and alternative spellings to the first 512 tokens within 8,192
UTF-16 units. It prefers a passage containing more distinct query words.
The result has up to 88 UTF-16 units plus optional leading and trailing
ellipses. Highlight offsets refer to the returned text and exclude the end.

On Android, the reader waits 150 ms for the visible rows to settle, then
processes them one at a time. It reads at most 32 KiB of HTML from each
eligible article and uses jsoup to extract body text without opening
linked resources. XZ and Zstandard still require decoding a whole cluster
on a cache miss. The stream is closed before parsing. Missing matches and
unreadable articles keep their title. The query remembers each preview
or failed attempt for up to 32 rows, including rows scrolled out of view.

Scrolling, changing the query or mode, navigating and dismissing the dialog
cancel pending work. The `openBlob` overload accepting a cancellation signal
checks it while waiting for the decoder, decompressing and reading the
stream. Other streams on the same archive stay usable.

## Split archives

Pass the first part to `ZimArchive.open(file)`. Place the parts in one
directory using the [Kiwix naming convention](https://moz-extension.kiwix.org/current/www/index.html),
for example `Atlas.zimaa`, `Atlas.zimab`, …, `Atlas.zimaz`, `Atlas.zimba`.
The base name must match exactly. Extensions are case-insensitive.
Each part is a consecutive slice of the same original file. Parts may
have different lengths. The reader never writes a joined copy.

On Android, add the folder and open `.zimaa` inside it. The URI of that
first document identifies the book. A standalone provider URI lacks the
folder context required for sibling discovery. The adapter streams the
directory listing and passes each matching name and a fresh-range opener
to `ZimVolumes.Builder`. The builder orders up to 676 parts, rejects gaps,
duplicates and empty ranges, and checks for overflow as it measures each
part. The header's checksum position must match the combined size.

`ZimVolumes` maps logical offsets by binary search. Each read stops at
the current part boundary so `ZimInput` can check for cancellation. At
most four part descriptors are open per archive. Reopening an evicted
Android asset checks the recorded range and backing size. The complete
checksum scan remains optional. A size check alone cannot detect swapped
parts of equal length.

## Compressed cluster limits

| Scope | Limit |
| --- | --- |
| Input per cluster | 18 MiB, 4096 blocks |
| XZ dictionary | Up to 64 MiB declared. The decoder allocates up to 32 KiB initially and grows to at most 16 MiB. No global array cache is used. |
| Zstandard window | Up to 128 MiB declared, 128 KiB per block. Only previously decoded bytes serve as history. |
| Decoded cluster | 16 MiB. Growth can temporarily retain the old array. The decoder also uses separate history or scratch space. |
| Per open archive | One active compressed extraction, one validated cached cluster up to 2 MiB. Closing drops the cache. |

Compressed extractions wait for the decoder with cancellation checks.
`extract` keeps the decoder slot while writing chunks of up to 32 KiB
to the caller. Avoid nested compressed extractions from the output
callback. `openBlob` releases the slot before returning the stream.
Stored reads and directory lookups are independent.

The Android adapter in `formats/ZimDocument.kt` prepares a local file or
seekable provider asset on a worker thread. It checks the source version
and limits each document to 32 live streams and 32 MiB of retained decoded
buffers. Shared buffers count once per open stream toward this limit.
Closing waits for accepted reads and releases any remaining streams.
The Android catalog resolves the home page and metadata and lists entries
in windows of 128 records. Each WebView session has a separate local HTTPS
origin. The reader disables scripts and external requests and searches the
current article. Title search tries the typed prefix and bounded variants
of capitalization and Unicode composition, preserving accents. It resolves
redirects, filters non-HTML resources and shows up to 32 distinct articles.

At viewport widths up to 640 CSS pixels, the Android adapter fits MediaWiki
`infobox` tables to the article and wraps long labels, values and references.
Wide `wikitable` elements and fixed-size `noresize` figures scroll horizontally
within the page. Captions stay in view when the illustration scrolls.
Image maps in those figures keep their pixel coordinates.
Navigation boxes (`div.navbox`) can scroll at any viewport width. These
rules apply to the HTML served to WebView and leave the archive unchanged.

## Reproduce the checks

With the project's installed JDK 21 selected, run from the project root.

```sh
. tools/env.sh
python3 tools/checks/check_zim_java.py
```

The runner compiles for Java 17 with warnings treated as errors and runs in
a 64 MiB JVM heap. It generates original temporary 5.0 and 6.3 fixtures and
tests multiblock frames, checksums, size limits, cancellation, concurrent
reads, bounded assets, split headers, trailers and compressed clusters,
and sparse files with offsets above 4 GiB. It downloads nothing.
Pass `--upstream-dir PATH`, `--unzstd-dir PATH` and `--xz-dir PATH` to verify local upstream
snapshots independently. The default checks need only
the files in the 404reader source archive.

The Gradle task `:app:checkZimKernel` runs before Android unit tests and writes
its report to `app/build/reports/zim-kernel/`. See the project's
[build instructions](../../docs/BUILDING.md) for the Gradle profiles.

After building the Android app, run
`python3 tools/checks/check_zim_package.py --apk PATH` from the project root
on the app APK. This checks the reader and UI classes, MIME filters and
attribution. It rejects test classes, ZIM and Glass files identified by name
or header, Xapian Java bindings and references to Xapian in ELF library names,
dependencies or dynamic symbols. Signature verification is a separate release step.

To exercise the Android folder provider, run the following command on an
isolated QA installation with the test APK installed.

```sh
adb -s "$SERIAL" shell am instrument -w -r -e suite zim-split \
    app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Expect eight passes covering the single-document hint, a missing part,
metadata and checksum verification after restoring it, full-text ranking,
highlighted excerpts, apostrophe variants and both search modes with back navigation.
The test creates six parts in a private QA folder.

## Measurements

The [Kiwix Russian Wikipedia mini archive](https://download.kiwix.org/zim/wikipedia/)
`wikipedia_ru_all_mini_2026-10.zim` has 5,980,164,091 bytes, 4,988,732 entries
and 4,966,742 titles. Its v1 title index lies beyond the 4 GiB mark. The file's
SHA-256 is `cd6513e5ffee00d0cbfb993ba8c851ee936ec1cdc7b87077cd715e44573ed5e1`.
An independent scan of all titles confirmed the first 32 matches in order
for each prefix, including shorter result sets and a miss. A separate reader
using libzstd 1.5.5 confirmed the sizes and SHA-256 digests of the home page
and 24 articles.

These are medians across three fresh JVMs on Linux x86-64, Ryzen AI Max+ 395,
JBR 21.0.10, with the flags below. The filesystem cache was left in place.
Times cover Java archive operations only. The Android title dialog also
waits for typing to pause, tries spelling variants and resolves redirects.

| Operation | Time | Input read by the archive |
| --- | ---: | ---: |
| Open the archive | 13.25 ms | 336 bytes |
| Open and extract the home page | 69.42 ms | 165,157 bytes |
| Locate the title index | 9.11 ms | 9,832 additional bytes |
| Repeat a literal prefix search, 200 samples per JVM | 0.342 ms median, 0.510 ms p95 | At most 28,820 bytes per query |
| Find an article by path and extract it, 192 samples per JVM | 3.969 ms median, 6.283 ms p95 | Depends on the cluster |

The reader opened the archive in place without creating an index on disk.
The largest cached cluster observed was 2,093,835 bytes. Peak process RSS
across the three runs reached 137,912 KiB, including the JVM with a 64 MiB
heap limit.

To reproduce, supply a local copy of the archive and run from the project root.
[ZimBenchmark](test/app/reader404/formats/zim/ZimBenchmark.java) prints article
digests and matching entry IDs before the eight timed rounds. Other inputs
need a main page, a title index and at least one HTML hit among 1–64 prefixes.

```sh
. tools/env.sh
classes=$(mktemp -d)
javac --release 17 -encoding UTF-8 -d "$classes" \
    $(find third_party/zim-java/src -name '*.java') \
    third_party/zim-java/test/app/reader404/formats/zim/ZimBenchmark.java
/usr/bin/time -f 'peak RSS %M KiB' java -Xmx64m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 \
    -cp "$classes" app.reader404.formats.zim.ZimBenchmark wikipedia_ru_all_mini_2026-10.zim \
    Москва Екатеринбург Русский История Байкал Космос Пермь Земля Река Театр Физика \
    Санкт-Петербург Россия Азия Вода Море Луна Лес День Ёлка Япония Библиотека Алтай Волга яяяяяяяНетСтатьи
```

### Android storage and bookmarks

The [isolated Android tests](../../app/src/androidTest/java/app/reader404/ui/ZimAcceptance.kt)
use generated archives. Two runs on a Huawei VOG-L29 running Android 10
restored the article, anchor and scroll position after copying a ZIM and
its folder's `.404reader` file to a new directory.

The `zim-recovery` suite follows an anchor, returns through history at offsets
of 360 and zero pixels, then opens an article one byte over the 4 MiB limit.
It checks the error message, the previous readable page and both directions
of navigation. Run it with the matching isolated debug and AndroidTest APKs.
Use `webview-handoff` to run the same checks after opening a bundled EPUB.
This also checks that the EPUB page was attached and finished loading before
the switch and that the ZIM article replaces it in the same activity.

```sh
adb -s "$SERIAL" shell am instrument -w -e suite zim-recovery \
  app.reader404.qa.test/app.reader404.AcceptanceRunner
adb -s "$SERIAL" shell am instrument -w -e suite webview-handoff \
  app.reader404.qa.test/app.reader404.AcceptanceRunner
```

For the 64-bit offset test, a sparse file placed a small uncompressed archive's
data above 4 GiB. It occupied 16 KiB on disk. Through the Storage Access
Framework the adapter read 3,314 bytes through the first page in 2.71–2.74 ms
and 105,614 bytes in total including 20 searches and article reads.
These numbers describe random access to a small fixture. They exclude
fixture generation, WebView rendering and the Wikipedia workload.

### Check a real archive on Android

The optional [archive test](../../app/src/androidTest/java/app/reader404/ui/ZimArchiveAcceptance.kt)
uses a disposable copy supplied by the tester. The standard test suite and
the APKs contain no encyclopedia data. Use the isolated `app.reader404.qa`
build and its matching AndroidTest APK with a specific device serial.
Choose an indexed, scrollable article with a local stylesheet, image and
link to a different article. The example uses the October 2026 Belarusian
[Wikibooks archive](https://download.kiwix.org/zim/wikibooks/).

```sh
set -e
folder="qa-zim-$(python3 -c 'import secrets; print(secrets.token_hex(8))')"
file=wikibooks_be_all_maxi_2026-10.zim
sample="files/fixtures/$folder/$file"
adb -s "$SERIAL" shell run-as app.reader404.qa mkdir -p files/fixtures
adb -s "$SERIAL" shell run-as app.reader404.qa mkdir "files/fixtures/$folder"
adb -s "$SERIAL" shell -T "run-as app.reader404.qa sh -c 'cat > $sample'" < "$file"
sha256sum "$file"
adb -s "$SERIAL" shell run-as app.reader404.qa sha256sum "$sample"
```

Check that the two hashes match. Run each suite once, in order, and check
for five numbered passes in the first report and two in the second.

```sh
for suite in zim-real zim-real-restore; do
    adb -s "$SERIAL" shell am instrument -w -e suite "$suite" \
        -e archive "$folder/$file" -e article XHTML \
        app.reader404.qa.test/app.reader404.AcceptanceRunner
done
adb -s "$SERIAL" shell run-as app.reader404.qa unlink "$sample"
adb -s "$SERIAL" shell run-as app.reader404.qa rmdir "files/fixtures/$folder"
```

To exercise full-text search instead of the default title prefix, add
`-e fullText xml` to the first invocation for this sample. The expected
article is still `XHTML`. Use a fresh directory for each pair of runs.

The first process opens the home page via SAF, searches for the article,
reads its resources through the local site handler, follows an internal
link and saves a bookmark after scrolling. The second process checks both
progress and bookmark restoration and clears the test document's reading
data. Compare the process IDs and positions in the two `ZIM_REAL` records.
UI times include polling and the search delay. Memory readings are process
PSS samples before and after each run.

### Results on six Kiwix archives

On a Huawei VOG-L29 running Android 10 with WebView 158.0.8127.92, all six
archives passed the five reading checks and the two restoration checks.
Each pair used separate app processes. Both the saved position and the
bookmark returned to the same article at 120 CSS pixels from the top.
The SHA-256 digests of the installed QA APKs matched before and after the
run. The largest observed cluster cache held 2,095,933 bytes.

Each time below is one observation in milliseconds. Home and Reopen start
when the app receives the URI and end after a WebView visual state callback.
Search includes the typing delay. These times depend on the device, the
document provider and the selected article.

| Kiwix archive | Article title | Home | Search | Article | Reopen |
| --- | --- | ---: | ---: | ---: | ---: |
| `wikibooks_be_all_maxi_2026-10.zim` | XHTML | 755 | 405 | 499 | 775 |
| `wikipedia_ru_physics_mini_2026-10.zim` | Вода | 1,217 | 398 | 657 | 1,022 |
| `wikiversity_ru_all_maxi_2026-10.zim` | PHP/Условные операторы | 945 | 348 | 576 | 995 |
| `wikipedia_ru_chemistry_maxi_2026-10.zim` | Атом | 1,198 | 397 | 914 | 1,302 |
| `wikivoyage_uk_all_maxi_2026-12.zim` | Київ | 1,034 | 400 | 676 | 1,053 |
| `russian.stackexchange.com_mul_all_2026-10.zim` | A Russian translation for "privacy" | 851 | 409 | 510 | 880 |

The physics mini archive contains SVG placeholders for some illustrations.
Two links in the water article point to absent entries for dynamic and
kinematic viscosity. This run exposed clipped values in the right column
of the infobox and preceded the narrow-screen layout adjustment.

### Narrow-screen follow-up

After the layout change, the same Huawei passed all 11 generated-archive
checks and all 42 reading and restoration checks on the six archives above.
The installed QA APKs matched the build's SHA-256 digests. The largest
observed cluster cache held 2,096,453 bytes.

In portrait at 360 dp, the values in the «Вода» infobox wrapped within the
right column. In «Атом», a WebView swipe exposed the right edge of the
diagram while the article stayed in place. The caption pixels were identical
before and after each swipe. Swiping back restored the original diagram.

### Switching documents on Android

Keep the QA activity in the foreground. With the isolated APKs installed,
run these suites in order to exercise the transitions between EPUB, ZIM and
CHM. Each command starts a new instrumentation process. Within
`webview-handoff`, the EPUB and ZIM share one activity.
The example uses the default QA package. The Huawei run used
`app.reader404.fixes.qa` to preserve an older QA build signed with a different key.

```sh
for suite in navigation-mode zim-recovery webview-handoff rendered-search-ui chm-layout zim
do
    adb -s "$SERIAL" shell am instrument -w -r -e suite "$suite" \
        app.reader404.qa.test/app.reader404.AcceptanceRunner
done
```

Check for 4, 4, 5, 1, 1 and 11 numbered status passes respectively and
`INSTRUMENTATION_CODE: -1` in each run. After the WebView changes at
`8f5e21d`, the Huawei VOG-L29 with Android 10 and WebView 158.0.8127.92
passed all 26 checks in sequence. Earlier attempts lost the foreground
during navigation, EPUB search, CHM layout selection and Wikibooks loading.
The same APKs passed the reruns without changes.

The six Kiwix archives above also passed all 42 reading and restoration
checks. After restarting the app, both saved progress and the bookmark
returned to the same article at the original offset of 120 CSS pixels.
The largest observed cluster cache held 2,095,933 bytes.

### Cancelling a selection and recreating the activity

To interrupt a file selection while the library is reading its saved
position, use the bundled EPUB, generated ZIM and PDF in `format-switch`.
This suite runs entirely in the isolated QA package.

```sh
adb -s "$SERIAL" shell am instrument -w -r -e suite format-switch \
    app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Expect five passes. Back cancels the selection while preserving both EPUB
matches. A second selection survives activity recreation. The ZIM keeps its
article, scroll offset and navigation history across another recreation.
Opening the PDF during a title search releases the ZIM, and reopening it
restores the same article and position.

### Repeated opens and interrupted search

For `zim-stress`, follow the [private copy instructions](#check-a-real-archive-on-android)
through the hash comparison. Run the following command before the bookmark
tests or cleanup. Replace `XHTML` with an indexed title if using a different
archive. Use the same cleanup commands to remove the copy afterwards.

```sh
adb -s "$SERIAL" shell am instrument -w -r -e suite zim-stress \
    -e archive "$folder/$file" -e article XHTML \
    app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Each of 24 cycles in one process opens the SAF URI, finds and displays the
article, releases the UI and document, then waits for the document to close.
The test checks for an open archive descriptor during reading and requires
zero archive descriptors and zero cached cluster bytes after each close.
The 49 `ZIM_STRESS` samples cover the initial state and both points in each
cycle. They include process PSS in KiB, managed and native heap usage in
bytes, total descriptor counts and cumulative archive bytes read for the
current document. After every sixth cycle, the test
requests garbage collection and records a separate `ZIM_RETAINED` sample.
It counts the documents and WebViews still reachable through weak references
from all cycles so far. Collection timing varies, so these counts and memory
samples are diagnostics. Compare them across cycles after WebView startup.

#### Full-text search under load

Pass `fullText` to `zim-stress` to exercise the index, previews and dialog
on each open. Keep the QA app in the foreground and run one instrumentation
suite at a time. The initial `archiveFds` count must be zero. After an
interrupted run, the reader may reopen the previous archive on startup.
Close it before measuring a fresh run.

Use one to eight distinct queries separated by `|`, up to
128 characters in total. Each query must fill the 32-result window and
provide highlighted previews for the first and last results. Choose a
starting article different from all first results. For example, with a
private copy of `wikipedia_ru_all_mini_2026-10.zim`, run

```sh
adb -s "$SERIAL" shell "am instrument -w -r -e suite zim-stress \
    -e archive '$folder/$file' -e article Москва \
    -e fullText 'атом|Атом водорода|Теория относительности|и вакуум|атом физика|физика' \
    app.reader404.qa.test/app.reader404.AcceptanceRunner"
```

Look for 24 passes, 24 `ZIM_SEARCH` records and `INSTRUMENTATION_CODE: -1`.
Each cycle compares the ordered results of every query with the first
cycle. The dialog cycles through the queries one at a time. It replaces a
pending query, waits for the first highlighted preview, scrolls the Compose
list forward and back, opens a result and returns to the starting article.
Run the same command without `-e fullText` for the title-only baseline.

For a short comparison on a shared device, add `-e cycles 6` to
`zim-stress` and use at most six queries. Expect six passes and one
retention sample. With the six queries above this exercises each query
once in the dialog and repeats every index lookup six times. Both the
short and default 24-cycle runs check cancellation and resource release.
Compare equal cycle counts and use the full run to assess retention
over time.

- `index` records the duration and bytes read by each document search.
  `titlesUs` and `firstUs` measure elapsed time from submitting the query
  to the corresponding UI state, including input and preview delays.
  `titlesBytes`, `firstBytes` and `scrollEndBytes` share the same starting
  counter. It includes concurrent reads from this document.
- `searchCancel` and `previewCancel` record requests to stop after observing
  at least 16 KiB of input, time to stop in microseconds and further
  reads. Check `cancelled` to distinguish a fast completion. Both operations must
  be interrupted at least once. The test retries the preview after each
  attempt.
- `forward` and `backward` contain the dialog's Android FrameMetrics
  total durations in microseconds during each scroll and settling period.
  Compare them with the display period from `refreshHz`. A duration over
  one period does not prove a missed presentation. `droppedReports` counts
  lost metric samples. The parallel arrays `layoutUs`, `drawUs` and
  `delayUs` report layout and measure, drawing and the system's unknown
  delay for each frame in microseconds.

#### Comparing ZIM result layouts

Run the command above with `-e suite zim-scroll` and the same six queries.
The suite opens the archive once. For each query it reads 32 results and
their previews before scrolling the dialog in three states.

- `pending` reserves space for previews while they are loading.
- `plain` shows the available text without highlights.
- `highlighted` shows the same text with the matched words highlighted.

The order cycles through all six permutations. Each pass scrolls down one
viewport and back to the top, then checks that the archive byte counter
has stayed unchanged. Expect 18 passes, 18 `ZIM_SCROLL` records and
`INSTRUMENTATION_CODE: -1`. Each record includes the query, state, list
height in pixels, refresh rate and the same frame metrics as `ZIM_SEARCH`.
Compare builds on the same device with the same window height. Use
`zim-stress` with `fullText` to measure scrolling during actual loading.

#### EPUB search during document switches

To check the effect of switching away during EPUB search, run the following
suite on the isolated QA build. Leave the screen unlocked and let the test
move its own task to the background and back.

```sh
adb -s "$SERIAL" shell am instrument -w -r -e suite rendered-search-resume \
    app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Expect two passes. The first requires a stopped activity and an incomplete
index. The second requires a complete index and checks the match counter,
chapter navigation and highlighting in both chapters without a new query.

On the Huawei VOG-L29 (Android 10, WebView 158.0.8127.92), Russian
Wikipedia Chemistry and Ukrainian Wikivoyage each completed 24 cycles
with normal collection and 24 with the extra collection requests. All 96
cycles had one descriptor for the open archive and released it and the
cluster cache on close. All eight weak-reference samples showed zero
remaining documents and WebViews. The EPUB check passed five times.
These measurements cover the reader process on this device.
