/* Applied only to libmobi translation units, never to the JNI bridge or libc. */
#include <stdlib.h>
#include <string.h>
#include "mobi_budget.h"
#define malloc reader_malloc
#define calloc reader_calloc
#define realloc reader_realloc
#define free reader_free
#define strdup reader_strdup
