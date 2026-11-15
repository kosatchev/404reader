#define _POSIX_C_SOURCE 200809L
#include "mobi_convert.h"
#include "mobi_budget.h"
#include "mobi.h"
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include <zlib.h>
#define MiB (1024u * 1024u)
#define MAX_ENTRIES 20000u
#define MAX_MEMBER (32u * MiB)
#define MAX_EXPANDED (128u * MiB)
typedef struct { char name[96]; uint32_t crc, size, offset; } Entry;
typedef struct { FILE *file; Entry *entries; size_t count, expanded; } Zip;
static int put16(FILE *f, uint16_t n) { return fputc(n & 255, f) != EOF && fputc(n >> 8, f) != EOF; }
static int put32(FILE *f, uint32_t n) { return put16(f, n & 65535) && put16(f, n >> 16); }
static int add(Zip *z, const char *name, const void *data, size_t size) {
    if (!data || size > MAX_MEMBER || z->count >= MAX_ENTRIES || strlen(name) >= sizeof(z->entries[0].name)
        || z->expanded + size > MAX_EXPANDED) return 0;
    Entry *e = &z->entries[z->count++]; strcpy(e->name, name);
    e->size = (uint32_t)size; e->crc = (uint32_t)crc32(0, data, (uInt)size);
    long offset = ftell(z->file); if (offset < 0 || (unsigned long)offset > UINT32_MAX) return 0;
    e->offset = (uint32_t)offset; z->expanded += size;
    FILE *f = z->file; uint16_t n = (uint16_t)strlen(name);
    return put32(f, 0x04034b50) && put16(f, 20) && put16(f, 0) && put16(f, 0)
        && put16(f, 0) && put16(f, 33) && put32(f, e->crc) && put32(f, e->size) && put32(f, e->size)
        && put16(f, n) && put16(f, 0) && fwrite(name, 1, n, f) == n && fwrite(data, 1, size, f) == size;
}
static int finish(Zip *z) {
    FILE *f = z->file; long start = ftell(f); if (start < 0) return 0;
    for (size_t i = 0; i < z->count; i++) {
        Entry *e = &z->entries[i]; uint16_t n = (uint16_t)strlen(e->name);
        if (!(put32(f, 0x02014b50) && put16(f, 20) && put16(f, 20) && put16(f, 0) && put16(f, 0)
            && put16(f, 0) && put16(f, 33) && put32(f, e->crc) && put32(f, e->size) && put32(f, e->size)
            && put16(f, n) && put16(f, 0) && put16(f, 0) && put16(f, 0) && put16(f, 0) && put32(f, 0)
            && put32(f, e->offset) && fwrite(e->name, 1, n, f) == n)) return 0;
    }
    long end = ftell(f); if (end < start) return 0;
    return put32(f, 0x06054b50) && put16(f, 0) && put16(f, 0) && put16(f, (uint16_t)z->count)
        && put16(f, (uint16_t)z->count) && put32(f, (uint32_t)(end - start)) && put32(f, (uint32_t)start)
        && put16(f, 0) && fflush(f) == 0;
}
static uint16_t be16(const unsigned char *b) { return ((uint16_t)b[0] << 8) | b[1]; }
static uint32_t be32(const unsigned char *b) { return ((uint32_t)be16(b) << 16) | be16(b + 2); }
static int preflight(FILE *f) {
    struct stat st; unsigned char head[78], record[8], zero[16];
    if (fstat(fileno(f), &st) || st.st_size > 128 * MiB) return 3;
    if (st.st_size < 94 || fread(head, 1, sizeof(head), f) != sizeof(head) || (memcmp(head + 60, "BOOKMOBI", 8) && memcmp(head + 60, "TEXtREAd", 8))) return 1;
    uint16_t count = be16(head + 76); if (count > MAX_ENTRIES) return 3;
    if (count < 2 || 78u + 8u * count > (uint64_t)st.st_size) return 1;
    uint32_t first = 0, previous = 0;
    for (uint16_t i = 0; i < count; i++) {
        if (fread(record, 1, 8, f) != 8) return 1;
        uint32_t offset = be32(record);
        if (offset < 78u + 8u * count || offset >= st.st_size || (i && offset <= previous)) return 1;
        if (!i) first = offset;
        previous = offset;
    }
    if (fseek(f, first, SEEK_SET) || fread(zero, 1, 16, f) != 16) return 1;
    if (be16(zero + 12)) return 2;
    if (be32(zero + 4) > 64 * MiB) return 3;
    rewind(f); return 0;
}
static int fixed(const MOBIData *m) {
    for (MOBIExthHeader *e = m->eh; e; e = e->next)
        if (e->tag == EXTH_FIXEDLAYOUT && e->size == 4 && !memcmp(e->data, "true", 4)) return 1;
    return 0;
}
int reader_mobi_convert(int input_fd, int output_fd) {
    int in = dup(input_fd), out = dup(output_fd); FILE *input = NULL, *output = NULL;
    MOBIData *m = NULL; MOBIRawml *raw = NULL; Zip z = {0}; int result = 1;
    reader_budget_begin();
    if (in < 0 || out < 0) goto done;
    input = fdopen(in, "rb"); if (!input) goto done; in = -1;
    output = fdopen(out, "wb"); if (!output) goto done; out = -1;
    result = preflight(input); if (result) goto done;
    result = 1; m = mobi_init(); if (!m) goto done;
    MOBI_RET ret = mobi_load_file(m, input);
    if (ret != MOBI_SUCCESS) { if (ret == MOBI_FILE_ENCRYPTED) result = 2; goto done; }
    if (!m->rh || !m->mh) goto done;
    if (mobi_is_encrypted(m) || (m->next && mobi_is_encrypted(m->next))) { result = 2; goto done; }
    if (fixed(m) || mobi_is_replica(m)) { result = 4; goto done; }
    if (m->rh->text_length > 64 * MiB || mobi_get_text_maxsize(m) > 64 * MiB) { result = 3; goto done; }
    raw = mobi_init_rawml(m); if (!raw) goto done;
    if (mobi_parse_rawml(raw, m) != MOBI_SUCCESS || !raw->markup) goto done;
    z.file = output; z.entries = calloc(MAX_ENTRIES, sizeof(Entry)); if (!z.entries) { result = 3; goto done; }
    static const char container[] = "<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>";
    if (!add(&z, "mimetype", "application/epub+zip", 20) || !add(&z, "META-INF/container.xml", container, sizeof(container)-1)) goto done;
    char name[96];
    MOBIPart *lists[] = {raw->markup, raw->flow ? raw->flow->next : NULL, raw->resources};
    const char *prefix[] = {"part", "flow", "resource"}; int has_opf = 0;
    for (size_t group = 0; group < 3; group++) {
        size_t parts = 0;
        for (MOBIPart *p = lists[group]; p; p = p->next) {
            if (++parts > MAX_ENTRIES) { result = 3; goto done; }
            if (!p->size) continue;
            MOBIFileMeta meta = mobi_get_filemeta_by_type(p->type);
            if (p->type == T_OPF) { strcpy(name, "OEBPS/content.opf"); has_opf = 1; }
            else snprintf(name, sizeof(name), "OEBPS/%s%05zu.%s", prefix[group], p->uid, meta.extension);
            if (!add(&z, name, p->data, p->size)) { result = 3; goto done; }
        }
    }
    if (has_opf && finish(&z)) result = 0;
done:
    free(z.entries);
    if (raw) mobi_free_rawml(raw);
    if (m) mobi_free(m);
    if (input) fclose(input); else if (in >= 0) close(in);
    if (output) { if (fclose(output) && !result) result = 1; } else if (out >= 0) close(out);
    if (reader_budget_failed()) result = 3;
    return result;
}
