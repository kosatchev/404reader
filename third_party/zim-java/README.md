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

- Provide one stable file or a read-only, seekable `FileChannel` and a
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
  streams or frames, retired record types, split archives and title or full-text search
  are outside this stage.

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
current article. Title and full-text indexes remain outside the Java API.

## Reproduce the checks

With the project's installed JDK 21 selected, run from the project root.

```sh
. tools/env.sh
python3 tools/checks/check_zim_java.py
```

The runner compiles for Java 17 with warnings treated as errors and runs in
a 64 MiB JVM heap. It generates original temporary 5.0 and 6.3 fixtures and
tests multiblock frames, checksums, size limits, cancellation, concurrent
reads, bounded assets and sparse files with offsets above 4 GiB. It downloads nothing.
Pass `--upstream-dir PATH`, `--unzstd-dir PATH` and `--xz-dir PATH` to verify local upstream
snapshots independently. The default checks need only
the files in the 404reader source archive.

The Gradle task `:app:checkZimKernel` runs before Android unit tests and writes
its report to `app/build/reports/zim-kernel/`. See the project's
[build instructions](../../docs/BUILDING.md) for the Gradle profiles.
