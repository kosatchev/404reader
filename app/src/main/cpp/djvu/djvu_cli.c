#include "djvu_reader.h"
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
int main(int argc,char **argv){
  if(argc<4)return 64;int in=open(argv[1],O_RDONLY),out=open(argv[2],O_WRONLY|O_CREAT|O_TRUNC,0600),a[7]={0};
  if(in<0||out<0)return 65;int64_t handle=reader_djvu_run(1,0,in,out,a);close(in);close(out);
  if(handle>=-4 && handle<=0){printf("%lld\n",(long long)handle);return (int)-handle;}
  int code=0;
  if(argv[3][0]=='e') {
    for(int round=0;round<12;round++) {
      a[0]=round%3;a[1]=256;a[2]=256;a[3]=16;a[4]=16;a[5]=128;a[6]=128;
      out=open(argv[2],O_WRONLY|O_TRUNC);code=(int)reader_djvu_run(2,handle,-1,out,a);close(out);if(code)break;
      out=open(argv[2],O_WRONLY|O_TRUNC);code=(int)reader_djvu_run(3,handle,-1,out,a);close(out);if(code)break;
    }
  } else if(argv[3][0]=='t'){
    a[0]=argc>4?atoi(argv[4]):0;out=open(argv[2],O_WRONLY|O_TRUNC);code=(int)reader_djvu_run(3,handle,-1,out,a);close(out);
  }else if(argv[3][0]=='r'){
    if(argc!=11)return 64;for(int i=0;i<7;i++)a[i]=atoi(argv[i+4]);out=open(argv[2],O_WRONLY|O_TRUNC);code=(int)reader_djvu_run(2,handle,-1,out,a);close(out);
  }
  reader_djvu_run(4,handle,-1,-1,a);printf("%d\n",code);return code<0?-code:code;
}
