#include "mobi_convert.h"
#include "mobi_budget.h"
#include <fcntl.h>
#include <stdio.h>
#include <unistd.h>
int main(int argc, char **argv) {
    if (argc != 3) return 64;
    int in = open(argv[1], O_RDONLY), out = open(argv[2], O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (in < 0 || out < 0) return 65;
    int result = reader_mobi_convert(in, out); close(in); close(out);
    printf("{\"status\":%d,\"peakBytes\":%zu}\n", result, reader_budget_peak());
    return result;
}
