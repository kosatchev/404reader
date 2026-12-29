# Java ZIM reader

This is a partial, read-only Java port of
[dignifiedquire/zim 0.5.0](https://github.com/dignifiedquire/zim/tree/82b897e479254601efdabc0f37c1cb9e7e20f7d3)
for 404reader. The port uses the [Apache-2.0](LICENSE) option.
[Provenance](UPSTREAM.txt) and [input hashes](upstream-manifest.json) identify the
upstream files used here. The project implements the Java port independently of
the upstream maintainers.

The Android app compiles only `src/`.
The reader has no Android, JNI, Rust or external Java dependencies.
The Java API can be used without the Android UI.

## Current contract

```java
try (ZimArchive archive = ZimArchive.open(file)) {
    ZimEntry page = archive.mainPage().orElseThrow(IOException::new);
    archive.extract(page.index(), output, 8L * 1024 * 1024);
}
```

The example accepts stored pages. The caller chooses the byte limit,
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
  payloads are read on demand. Close the stream before closing the archive.
- Compressed clusters return an explicit unsupported-codec error.

## Reproduce the checks

With the project's installed JDK 21 selected, run from the project root.

```sh
. tools/env.sh
python3 tools/checks/check_zim_java.py
```

The runner compiles for Java 17 with warnings treated as errors and runs in
a 64 MiB JVM heap. It generates original temporary 5.0 and 6.3 fixtures and
tests redirects, bounds, cancellation and sparse offsets above 4 GiB.
Pass `--upstream-dir PATH` to verify a local upstream snapshot.
The default checks need only the files in the 404reader source archive.

The Gradle task `:app:checkZimKernel` runs before Android unit tests and writes
its report to `app/build/reports/zim-kernel/`. See the project's
[build instructions](../../docs/BUILDING.md) for the Gradle profiles.
