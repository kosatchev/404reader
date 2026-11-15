#include "mobi_budget.h"
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
/* Per-decoding-thread allocations; memory returned to libmobi stays on that thread. */
typedef union { max_align_t alignment; size_t size; } Header;
static _Thread_local size_t used, peak;
static _Thread_local int failed;
static _Thread_local struct timespec start;
#define LIMIT (256u * 1024u * 1024u)
void reader_budget_begin(void) { used = peak = 0; failed = 0; clock_gettime(CLOCK_MONOTONIC, &start); }
int reader_budget_failed(void) { return failed; }
size_t reader_budget_peak(void) { return peak; }
static int allowed(size_t n, size_t previous) {
    struct timespec now; clock_gettime(CLOCK_MONOTONIC, &now);
    if (n > LIMIT || used - previous > LIMIT - n || now.tv_sec - start.tv_sec > 75) {
        failed = 1; return 0;
    }
    return 1;
}
void *reader_malloc(size_t n) {
    if (!allowed(n, 0)) return NULL;
    Header *h = malloc(sizeof(Header) + n);
    if (!h) { failed = 1; return NULL; }
    h->size = n; used += n; if (used > peak) peak = used;
    return h + 1;
}
void reader_free(void *p) { if (p) { Header *h = (Header *)p - 1; used -= h->size; free(h); } }
void *reader_calloc(size_t n, size_t size) {
    if (size && n > SIZE_MAX / size) { failed = 1; return NULL; }
    void *p = reader_malloc(n * size); if (p) memset(p, 0, n * size); return p;
}
void *reader_realloc(void *p, size_t n) {
    if (!p) return reader_malloc(n);
    if (!n) { reader_free(p); return NULL; }
    Header *old = (Header *)p - 1; size_t previous = old->size;
    if (!allowed(n, previous)) return NULL;
    Header *h = realloc(old, sizeof(Header) + n);
    if (!h) { failed = 1; return NULL; }
    h->size = n; used = used - previous + n; if (used > peak) peak = used;
    return h + 1;
}
char *reader_strdup(const char *s) { size_t n = strlen(s) + 1; char *p = reader_malloc(n); if (p) memcpy(p, s, n); return p; }
