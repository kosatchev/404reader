#ifndef READER_TIFF_H
#define READER_TIFF_H
#include <stdint.h>
__attribute__((visibility("default"))) int reader_tiff_info(int fd, uint32_t info[3]);
__attribute__((visibility("default"))) int reader_tiff_decode(int fd, uint32_t width, uint32_t height, uint8_t *rgba);
#endif
