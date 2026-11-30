#include "djvu_reader.h"
#include "djvu.h"
#include <math.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#define MIB (1024u*1024u)
#define BUDGET (256u*MIB)
#define GLOBAL_BUDGET (384u*MIB)
#define MAX_TEXT (2u*MIB)
typedef union { max_align_t alignment; size_t size; } Header;
typedef struct {
  djvu_ctx *ctx; djvu_doc *doc; unsigned char *data;
  size_t used; int limited, fatal, page, subsample;
  djvu_image *image;
} Reader;
static size_t global_used;
static void *allocate(void *user, void *ctx, size_t size) {
  (void)ctx; Reader *r=user;
  if (size>BUDGET-r->used || size>GLOBAL_BUDGET-global_used || size>SIZE_MAX-sizeof(Header)) {r->limited=1;return NULL;}
  Header *h=malloc(sizeof(Header)+size);if(!h){r->limited=1;return NULL;}
  h->size=size;r->used+=size;global_used+=size;return h+1;
}
static void release(void *user, void *ctx, void *p) {
  (void)ctx;if(!p)return;Reader *r=user;Header *h=(Header*)p-1;r->used-=h->size;global_used-=h->size;free(h);
}
static void lock(void *user,void *ctx){(void)user;(void)ctx;} /* All calls run on one service worker. */
static void diagnostic(void *user,djvu_severity severity,const char *message){
  (void)message;if(severity>=DJVU_SEVERITY_ERROR)((Reader*)user)->fatal=1;
}
static void destroy(Reader *r){
  if(!r)return;
  if(r->image)djvu_image_destroy(r->ctx,r->image);
  if(r->doc)djvu_doc_close(r->doc);
  if(r->ctx)djvu_ctx_free(r->ctx);
  release(r,NULL,r->data);free(r);
}
static void string(FILE *out,const char *s,size_t max){
  fputc('"',out);
  if(s)for(size_t i=0;s[i]&&i<max;i++){
    unsigned char c=(unsigned char)s[i];
    if(c=='"'||c=='\\'){fputc('\\',out);fputc(c,out);}
    else if(c<32)fprintf(out,"\\u%04x",c);
    else fputc(c,out);
  }
  fputc('"',out);
}
static void outline(FILE *out,djvu_outline_item *item,int depth,int *count){
  if(!item||depth>32||*count>=10000)return;
  for(int i=0;i<item->nchildren&&*count<10000;i++){
    djvu_outline_item *child=&item->children[i];
    if(child->page_no>=0){if((*count)++)fputc(',',out);fputc('[',out);string(out,child->title,1024);fprintf(out,",%d,%d]",child->page_no,depth);}
    outline(out,child,depth+1,count);
  }
}
static int info(Reader *r,FILE *out){
  int count=djvu_doc_page_count(r->doc);if(count<1)return -1;if(count>10000)return -2;
  fputs("{\"sizes\":[",out);
  for(int i=0;i<count;i++){
    djvu_page_info pi;djvu_render_info ri;
    if(djvu_doc_page_info(r->doc,i,&pi)||pi.width<1||pi.height<1)return -1;
    if(pi.width>32768||pi.height>32768||(uint64_t)pi.width*pi.height>128u*MIB)return -2;
    if(djvu_page_render_info(r->doc,i,1,&ri))return -1;
    fprintf(out,"%s[%d,%d,%d]",i?",":"",ri.width,ri.height,pi.dpi);
  }
  fputs("],\"outline\":[",out);djvu_outline_item *toc=djvu_doc_outline(r->doc);int items=0;outline(out,toc,0,&items);
  if(toc)djvu_outline_destroy(r->ctx,toc);
  fputs("]}",out);return r->limited?-2:0;
}
static void rectangle(FILE *out,const djvu_page_info *pi,int x,int y,int w,int h){
  double l=fmax(0,fmin(1,(double)x/pi->width)),t=fmax(0,fmin(1,(double)y/pi->height));
  double right=fmax(l,fmin(1,(double)((int64_t)x+w)/pi->width)),bottom=fmax(t,fmin(1,(double)((int64_t)y+h)/pi->height));
  /* The codec rotates pixels counter-clockwise by INFO's angle. Text/link zones are unrotated. */
  if(pi->rotation==90)fprintf(out,"%.8f,%.8f,%.8f,%.8f",t,1-right,bottom,1-l);
  else if(pi->rotation==180)fprintf(out,"%.8f,%.8f,%.8f,%.8f",1-right,1-bottom,1-l,1-t);
  else if(pi->rotation==270)fprintf(out,"%.8f,%.8f,%.8f,%.8f",1-bottom,l,1-t,right);
  else fprintf(out,"%.8f,%.8f,%.8f,%.8f",l,t,right,bottom);
}
static void zones(FILE *out,const djvu_page_info *pi,djvu_text_zone *zone,int depth,int *count,size_t textlen){
  if(!zone||depth>32||*count>=50000)return;
  if((zone->type==DJVU_ZONE_WORD||zone->nchildren==0)&&zone->text_length>0&&zone->text_offset>=0
     &&(uint64_t)zone->text_offset+zone->text_length<=textlen&&zone->w>0&&zone->h>0){
    if((*count)++)fputc(',',out);
    fprintf(out,"[%d,%d,",zone->text_offset,zone->text_length);
    rectangle(out,pi,zone->x,zone->y,zone->w,zone->h);fputc(']',out);return;
  }
  for(int i=0;i<zone->nchildren;i++)zones(out,pi,&zone->children[i],depth+1,count,textlen);
}
static int destination(Reader *r,const char *url){
  if(!url||url[0]!='#')return -1;
  char *end;long number=strtol(url+1,&end,10);
  if(*end==0&&number>0&&number<=djvu_doc_page_count(r->doc))return (int)number-1;
  return djvu_doc_page_by_name(r->doc,url);
}
static int text(Reader *r,int page,FILE *out){
  djvu_page_info pi;if(djvu_doc_page_info(r->doc,page,&pi))return -1;
  djvu_page_text_zones *z=djvu_page_text_get_zones(r->doc,page);
  const char *value=z?z->text:"";size_t n=value?strnlen(value,MAX_TEXT+1):0;
  if(n>MAX_TEXT){if(z)djvu_text_zones_destroy(r->ctx,z);return -2;}
  fputs("{\"text\":",out);string(out,value,n);fputs(",\"zones\":[",out);int count=0;
  if(z){zones(out,&pi,z->root,0,&count,n);djvu_text_zones_destroy(r->ctx,z);}
  fputs("],\"links\":[",out);djvu_page_links *links=djvu_page_get_links(r->doc,page);
  if(links){for(int i=0;i<links->nlinks&&i<10000;i++){
    djvu_link *link=&links->links[i];if(i)fputc(',',out);fputc('[',out);rectangle(out,&pi,link->x,link->y,link->w,link->h);
    fprintf(out,",%d,",destination(r,link->url));string(out,link->url,4096);fputc(']',out);
  }djvu_page_links_destroy(r->ctx,links);}
  fputs("]}",out);return r->limited?-2:0;
}
static int render(Reader *r,const int a[7],FILE *out){
  int page=a[0],width=a[1],height=a[2],left=a[3],top=a[4],tw=a[5],th=a[6];
  if(width<1||height<1||width>1000000||height>1000000||left<0||top<0||tw<1||th<1||tw>2048||th>2048
     ||(int64_t)left+tw>width||(int64_t)top+th>height)return -2;
  djvu_render_info ri;if(djvu_page_render_info(r->doc,page,1,&ri))return -1;
  int sx=width>1?(ri.width-1)/(width-1):ri.width;
  int sy=height>1?(ri.height-1)/(height-1):ri.height;
  int sub=sx<sy?sx:sy;if(sub<1)sub=1;
  /* Bound the retained source raster, including very large scans. */
  while((uint64_t)((ri.width+sub-1)/sub)*((ri.height+sub-1)/sub)>24u*MIB)sub++;
  if(!r->image||r->page!=page||r->subsample!=sub){
    if(r->image){djvu_image_destroy(r->ctx,r->image);r->image=NULL;}
    if(r->page>=0&&r->page!=page)djvu_doc_drop_page_cache(r->doc,r->page);
    r->image=djvu_page_render(r->doc,page,sub);r->page=page;r->subsample=sub;
    if(!r->image||r->limited) {
      if(r->image){djvu_image_destroy(r->ctx,r->image);r->image=NULL;}
      return r->limited?-2:-1;
    }
  }
  djvu_image *im=r->image;unsigned char *row=allocate(r,NULL,(size_t)tw*4);if(!row)return -2;
  int channels=im->format==DJVU_FORMAT_GRAY8?1:3;
  for(int y=0;y<th;y++){
    double sy=((double)(top+y)+.5)*im->height/height-.5;
    sy=fmax(0,fmin(im->height-1,sy));int y0=(int)sy,y1=y0+1<im->height?y0+1:y0;double fy=sy-y0;
    for(int x=0;x<tw;x++){
      double sx=((double)(left+x)+.5)*im->width/width-.5;sx=fmax(0,fmin(im->width-1,sx));
      int x0=(int)sx,x1=x0+1<im->width?x0+1:x0;double fx=sx-x0;
      for(int c=0;c<3;c++){
        int channel=channels==1?0:c;
        const unsigned char *p0=im->data+(size_t)y0*im->stride,*p1=im->data+(size_t)y1*im->stride;
        double v=(p0[x0*channels+channel]*(1-fx)+p0[x1*channels+channel]*fx)*(1-fy)
          +(p1[x0*channels+channel]*(1-fx)+p1[x1*channels+channel]*fx)*fy;
        row[x*4+c]=(unsigned char)(v+.5);
      }row[x*4+3]=255;
    }
    if(fwrite(row,4,(size_t)tw,out)!=(size_t)tw){release(r,NULL,row);return -1;}
  }
  release(r,NULL,row);return 0;
}
int64_t reader_djvu_run(int op,int64_t handle,int input,int output,const int args[7]){
  Reader *r=(Reader*)(uintptr_t)handle;FILE *out=NULL;int code=-1;
  if(op==4){destroy(r);return 0;}
  int fd=dup(output);if(fd<0)return -1;out=fdopen(fd,"wb");if(!out){close(fd);return -1;}
  if(op==1){
    struct stat st;if(fstat(input,&st)||st.st_size<16)goto done;
    if(st.st_size>128*MIB){code=-2;goto done;}
    r=calloc(1,sizeof(*r));if(!r){code=-2;goto done;}r->page=-1;
    r->data=allocate(r,NULL,(size_t)st.st_size);if(!r->data){code=-2;goto done;}
    size_t at=0;while(at<(size_t)st.st_size){ssize_t n=pread(input,r->data+at,(size_t)st.st_size-at,(off_t)at);if(n<=0)goto done;at+=(size_t)n;}
    if(memcmp(r->data,"AT&TFORM",8))goto done;
    if(!memcmp(r->data+12,"DJVM",4)) {
      for(size_t pos=16;pos+9<=(size_t)st.st_size;) {
        const unsigned char *p=r->data+pos+4;
        uint32_t length=((uint32_t)p[0]<<24)|((uint32_t)p[1]<<16)|((uint32_t)p[2]<<8)|p[3];
        if((uint64_t)pos+8+length>(uint64_t)st.st_size)goto done;
        if(!memcmp(r->data+pos,"DIRM",4)&&length>0&&!(r->data[pos+8]&128)){code=-3;goto done;}
        pos+=8+(size_t)length+(length&1);
      }
    }
    djvu_init();r->ctx=djvu_ctx_new(allocate,release,lock,lock,diagnostic,r);if(!r->ctx){code=-2;goto done;}
    djvu_ctx_set_cache_per_page(r->ctx,1);
    r->doc=djvu_doc_open(r->ctx,r->data,(size_t)st.st_size);if(!r->doc){code=r->limited?-2:-1;goto done;}
    code=info(r,out);
  }else if(r&&r->doc){r->limited=r->fatal=0;code=op==2?render(r,args,out):op==3?text(r,args[0],out):-1;}
done:
  if(code==0&&ftell(out)>8*MIB)code=-2;
  if(fclose(out)&&code==0)code=-1;
  if(op==1){if(code){destroy(r);return code;}return (int64_t)(uintptr_t)r;}
  return code;
}
