#include "reader_tiff.h"
#include <stdlib.h>
#include <stdio.h>
#include <fcntl.h>
#include <unistd.h>
int main(int argc,char **argv) {
 if(argc<2)return 2;int fd=open(argv[1],O_RDONLY);if(fd<0)return 3;
 uint32_t info[3];int ok=reader_tiff_info(fd,info);
 if(argc==2){if(ok)printf("%u %u %u\n",info[0],info[1],info[2]);close(fd);return ok?0:4;}
 if(argc!=5){close(fd);return 2;}
 uint32_t w=(uint32_t)strtoul(argv[3],NULL,10),h=(uint32_t)strtoul(argv[4],NULL,10);
 if(w>3072||h>3072||(uint64_t)w*h>2000000){close(fd);return 5;}
 uint8_t *data=malloc((size_t)w*h*4+1);if(!data){close(fd);return 6;}
 ok=reader_tiff_decode(fd,w,h,data);close(fd);
 if(ok){FILE *out=fopen(argv[2],"wb");if(!out){free(data);return 7;}ok=fwrite(data,4,(size_t)w*h,out)==(size_t)w*h;fclose(out);}
 free(data);return ok?0:4;
}
