#include "reader_tiff.h"
#include <tiffio.h>
#include <stdlib.h>
#include <unistd.h>
#include <stdarg.h>
#include <limits.h>

static int quiet(TIFF *t, void *u, const char *m, const char *f, va_list ap) {
  (void)t;(void)u;(void)m;(void)f;(void)ap;return 1;
}
static TIFF *open_tiff(int fd) {
  int copy=dup(fd);if(copy<0)return NULL;
  if(lseek(copy,0,SEEK_SET)<0){close(copy);return NULL;}
  TIFFOpenOptions *options=TIFFOpenOptionsAlloc();if(!options){close(copy);return NULL;}
  TIFFOpenOptionsSetMaxSingleMemAlloc(options,16*1024*1024);
  TIFFOpenOptionsSetMaxCumulatedMemAlloc(options,48*1024*1024);
  TIFFOpenOptionsSetErrorHandlerExtR(options,quiet,NULL);
  TIFFOpenOptionsSetWarningHandlerExtR(options,quiet,NULL);
  TIFF *t=TIFFFdOpenExt(copy,"404reader","r",options);
  TIFFOpenOptionsFree(options);if(!t)close(copy);return t;
}
static int dimensions(TIFF *t,uint32_t *w,uint32_t *h) {
  return TIFFGetField(t,TIFFTAG_IMAGEWIDTH,w)&&TIFFGetField(t,TIFFTAG_IMAGELENGTH,h)
      &&*w>0&&*h>0&&*w<=2000000&&*h<=2000000;
}
int reader_tiff_info(int fd,uint32_t info[3]) {
  TIFF *t=open_tiff(fd);if(!t)return 0;
  uint16_t o=1;int ok=dimensions(t,info,info+1);
  TIFFGetFieldDefaulted(t,TIFFTAG_ORIENTATION,&o);info[2]=o>=1&&o<=8?o:1;
  TIFFClose(t);return ok;
}
int reader_tiff_decode(int fd,uint32_t ow,uint32_t oh,uint8_t *rgba) {
  if(!ow||!oh||ow>3072||oh>3072||(uint64_t)ow*oh>2000000||!rgba)return 0;
  TIFF *t=open_tiff(fd);if(!t)return 0;
  uint32_t w,h;if(!dimensions(t,&w,&h)){TIFFClose(t);return 0;}
  TIFFSetField(t,TIFFTAG_ORIENTATION,ORIENTATION_TOPLEFT);
  TIFFRGBAImage image;char message[1024];
  if(!TIFFRGBAImageBegin(&image,t,1,message)){TIFFClose(t);return 0;}
  image.req_orientation=ORIENTATION_TOPLEFT;
  // Small output bands cover just the rows sampled by the requested resolution.
  uint32_t band_rows=32;
  if((uint64_t)w*band_rows*4>8*1024*1024)band_rows=(8*1024*1024)/(w*4);
  if(!band_rows)band_rows=1;
  uint32_t *band=malloc((size_t)w*band_rows*4);
  if(!band){TIFFRGBAImageEnd(&image);TIFFClose(t);return 0;}
  uint32_t band_y=UINT32_MAX,band_end=0;int ok=1;
  for(uint32_t y=0;y<oh&&ok;y++) {
    uint32_t sy=(uint32_t)((uint64_t)y*h/oh);
    if(band_y==UINT32_MAX||sy>=band_end) {
      band_y=sy;uint32_t rows=h-sy<band_rows?h-sy:band_rows;band_end=sy+rows;
      image.row_offset=(int)sy;image.col_offset=0;
      if(!TIFFRGBAImageGet(&image,band,w,rows)){ok=0;break;}
    }
    for(uint32_t x=0;x<ow;x++) {
      uint32_t sx=(uint32_t)((uint64_t)x*w/ow),pixel=band[(size_t)(sy-band_y)*w+sx];
      size_t p=((size_t)y*ow+x)*4;
      rgba[p]=TIFFGetR(pixel);rgba[p+1]=TIFFGetG(pixel);rgba[p+2]=TIFFGetB(pixel);rgba[p+3]=TIFFGetA(pixel);
    }
  }
  free(band);TIFFRGBAImageEnd(&image);TIFFClose(t);return ok;
}
