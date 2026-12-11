# rars Java port

A read-only, pure JVM port of selected decoding code from
[bitplane/rars](https://github.com/bitplane/rars/tree/65eb9496f3ec7100f259b6fab12253fe59efd89b).
This is a derived port by the 404reader project, not an official upstream Java release.
The exact upstream snapshot, attribution and file hashes are in `UPSTREAM.txt` and
`upstream-manifest.json`; the original Apache-2.0 licence is preserved in `LICENSE`.

The app includes `src/` directly, with a small CBR adapter. The kernel can also be
compiled and tested separately from Gradle and Android.
No Rust/Cargo, Android classes, JNI, external process, or Java library dependency
is required to compile or run this kernel.

Implemented:

- bounded RAR4/RAR5 header indexing, CRC validation and legacy Unicode names;
- stored entries, RAR4 unpack-15, unpack-20/26 LZ/audio, unpack-29 LZ/PPMd,
  and RAR5-v0/RAR7-v1 LZ/Huffman decoding;
- retained sequential solid history and replay for backwards or late requests;
- RAR7's 80-code distance alphabet, wide fields and fractional dictionaries,
  RAR5 compatibility headers and mixed-version solid streams;
- the six native RAR4 standard filters, including records embedded in PPMd;
- streaming RAR5 DELTA, E8, E8E9 and ARM filters with bounded buffers;
- CRC32 and BLAKE2sp verification, including archives that supply only BLAKE2sp;
- interruption/caller cancellation, limited metadata/dictionaries/output, explicit
  resource ownership and propagation of source/sink failures.

Passwords, multipart archives, RAR13 containers, SFX, generic VM programs
and unsupported filter layouts have explicit errors. Unknown optional hash types
are skipped; declared BLAKE2sp hashes must be complete and match the output.
Archive names are returned as metadata; the kernel never creates archive paths.
The caller owns output streams and must discard partial output after an error.
The default dictionary limit remains 64 MiB. A solid stream retains its allocated
history when later headers declare smaller dictionaries; growth beyond the
initial allocation is explicitly refused. RAR7 fixtures are original generated
streams independently checked by UNRAR; see `testdata/rar7-provenance.json`.

Run the isolated tests with the installed project JDK:

```sh
. tools/env.sh
python3 tools/checks/check_rars_java.py --output-dir local/validation/rars-java/review
```

The runner compiles Java 17 bytecode with warnings treated as errors, then runs on
the JVM with a 128 MiB heap. It does not invoke Gradle, download a tool, execute
UNRAR, or build/install an APK. Existing independently encoded CBRs are compared
byte for byte with their original PNGs. The filter fixtures and frozen BLAKE2sp
vectors have independent expected results; see `testdata/LICENSES.md` and
`testdata/provenance.json`. The app tests also cover CBR caching and recovery;
the `rar-benchmark` instrumentation suite compares the same inputs on old and new QA APKs.
