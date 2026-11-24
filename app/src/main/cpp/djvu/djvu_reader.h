#ifndef READER_DJVU_H
#define READER_DJVU_H
#include <stdint.h>
/* A handle is confined to the decoder worker; close after all operations finish.
   Ops: 1 open (+ input fd), 2 RGBA tile, 3 text/links, 4 close. Output FD is borrowed.
   Return handle for open, zero for other successful ops; -1 malformed, -2 limit, -3 indirect. */
int64_t reader_djvu_run(int op, int64_t handle, int input_fd, int output_fd, const int args[7]);
#endif
