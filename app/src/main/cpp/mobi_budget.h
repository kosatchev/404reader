#ifndef READER_MOBI_BUDGET_H
#define READER_MOBI_BUDGET_H
#include <stddef.h>
void reader_budget_begin(void);
int reader_budget_failed(void);
size_t reader_budget_peak(void);
void *reader_malloc(size_t n);
void *reader_calloc(size_t n, size_t size);
void *reader_realloc(void *p, size_t n);
void reader_free(void *p);
char *reader_strdup(const char *s);
#endif
