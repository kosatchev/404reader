# Fixture licensing

The `.rar` archives are selected from bitplane/rars at commit
`65eb9496f3ec7100f259b6fab12253fe59efd89b`. The pinned inventory
`crates/rars/tests/fixtures/LICENSES.md` identifies these paths as synthetic files
made for rars, released under Apache-2.0. No exception-listed third-party archive
or proprietary SFX stub is included. The selection covers RAR 1.5/2.x/3.x and
RAR5, PPMd, standard filters, solid history and boundary cases.

`provenance.json` records exact source paths, archive SHA-256, member names and
expected payload SHA-256. The `.bin` reference files were extracted with an
independently installed UNRAR 7.00. For the intentionally shortened final-match
fixtures, the first member's expected data is its declared-size prefix, separately
verified against the rewritten CRC; this exception is recorded per member.
`negative-provenance.json` records two non-standard VM archives expected to be
refused, with no decoded payload supplied.

`blake2sp-vectors.txt` contains frozen digests of the documented synthetic byte
pattern, obtained with an independently installed 7-Zip. Neither reference binary
is redistributed or required to build or test this port. See `../LICENSE`.

`filter7-*.rar`, `blocks7.rar`, their `.bin` payloads and the RAR7 CBRs under
`testdata/comics/` are original 404reader fixtures under Apache-2.0. The source
generator is `tools/fixtures/create_rar7_fixtures.py`; each stream was decoded
with an independently installed UNRAR 7.00. `rar7-provenance.json` records the
generator and reference hashes, archive paths and independently checked payloads.
This also covers `mixed-images7.cbr`, whose original images are retained under
`testdata/images/` and listed individually in that manifest.
