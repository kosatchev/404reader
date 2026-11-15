"""Small little-endian ELF reader for native Android package receipts."""
import struct

def dynamic_info(data):
    assert data[:4]==b'\x7fELF' and data[5]==1
    is64=data[4]==2
    off=struct.unpack_from('<Q' if is64 else '<I',data,40 if is64 else 32)[0]
    size,count,names=struct.unpack_from('<HHH',data,58 if is64 else 46)
    fmt='<IIQQQQIIQQ' if is64 else '<IIIIIIIIII'
    sections=[struct.unpack_from(fmt,data,off+size*i)for i in range(count)]
    def content(section):return data[section[4]:section[4]+section[5]]
    def string(table,index):return table[index:table.index(b'\0',index)].decode('ascii')
    labels=content(sections[names]);byname={string(labels,s[0]):s for s in sections}
    strings=content(byname['.dynstr']);symbols=content(byname['.dynsym'])
    exported=set();imported=set();stride=24 if is64 else 16
    for pos in range(0,len(symbols),stride):
        name=struct.unpack_from('<I',symbols,pos)[0]
        section=struct.unpack_from('<H',symbols,pos+(6 if is64 else 14))[0]
        if name:(exported if section else imported).add(string(strings,name))
    dynamic=content(byname['.dynamic']);needed=[];soname=None;stride=16 if is64 else 8
    for pos in range(0,len(dynamic),stride):
        tag,value=struct.unpack_from('<QQ'if is64 else '<II',dynamic,pos)
        if tag==1:needed.append(string(strings,value))
        if tag==14:soname=string(strings,value)
    return {'needed':needed,'soname':soname,'exported':exported,'imported':imported}
