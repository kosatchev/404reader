#ifndef READER_MOBI_CONVERT_H
#define READER_MOBI_CONVERT_H
/* 0 success; 1 malformed; 2 DRM; 3 budget; 4 unsupported fixed layout. FDs remain owned by caller. */
int reader_mobi_convert(int input_fd, int output_fd);
#endif
