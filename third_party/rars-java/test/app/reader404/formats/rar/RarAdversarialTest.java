/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;

/** Semantic framing cases with valid header CRCs; failures are accumulated, never capped. */
public final class RarAdversarialTest {
    private static final byte[] PAYLOAD = {1,2,3,4};
    private static Path directory;
    private static final List<String> failures = new ArrayList<>();
    private static int passed;
    @FunctionalInterface private interface Check { void run() throws Exception; }

    private static void test(String name, Check action) {
        try { action.run(); passed++; System.out.println("PASS adversarial " + name); }
        catch (Exception | AssertionError failure) {
            failures.add(name + ": " + failure);
            System.out.println("FAIL adversarial " + name + ": " + failure);
        }
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    static byte[] join(byte[]... arrays) {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        for (byte[] bytes : arrays) result.writeBytes(bytes);
        return result.toByteArray();
    }
    static byte[] vint(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        do { int part = (int) (value & 127); value >>>= 7; out.write(part | (value == 0 ? 0 : 128)); } while (value != 0);
        return out.toByteArray();
    }
    static long crc(byte[] bytes) { CRC32 crc = new CRC32(); crc.update(bytes); return crc.getValue(); }
    private static byte[] word(long n) { return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((int) n).array(); }
    static byte[] block4(int kind, int flags, byte[] body) {
        byte[] header = join(ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put((byte) kind)
                .putShort((short) flags).putShort((short) (body.length + 7)).array(), body);
        return join(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) crc(header)).array(), header);
    }
    private static byte[] file4(int flags, byte[] suffix) {
        return file4(flags,suffix,"a.png".getBytes(StandardCharsets.UTF_8));
    }
    private static byte[] file4(int flags, byte[] suffix, byte[] name) {
        byte[] fixed = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN).putInt(4).putInt(4).put((byte) 3)
                .putInt((int) crc(PAYLOAD)).putInt(0).put((byte) 29).put((byte) 0x30).putShort((short) name.length)
                .putInt(0100644).array();
        return join(block4(0x74, 0x8000 | flags, join(fixed, name, suffix)), PAYLOAD);
    }
    private static byte[] archive4(byte[] member, byte[] extra) {
        return join(new byte[] {'R','a','r','!',26,7,0}, block4(0x73,0,new byte[6]), extra, member,block4(0x7b,0,new byte[0]));
    }
    static byte[] block5(int type, int flags, byte[] body, byte[] data, byte[] extra) {
        int actual = flags | (data.length == 0 ? 0 : 2) | (extra.length == 0 ? 0 : 1);
        byte[] fields = join(vint(type),vint(actual), extra.length==0 ? new byte[0] : vint(extra.length),
                data.length==0 ? new byte[0] : vint(data.length),body,extra);
        byte[] header = join(vint(fields.length),fields);
        return join(word(crc(header)),header,data);
    }
    static byte[] extra(long kind, byte[] payload) { byte[] bytes=join(vint(kind),payload);return join(vint(bytes.length),bytes); }
    private static byte[] file5(byte[] extra) {
        return file5(2,extra,crc(PAYLOAD));
    }
    private static byte[] file5(int type, byte[] extra, long checksum) {
        byte[] name="a.png".getBytes(StandardCharsets.UTF_8);
        return block5(type,0,join(vint(4),vint(4),vint(0100644),word(checksum),vint(0),vint(1),vint(name.length),name),PAYLOAD,extra);
    }
    private static byte[] archive5(byte[] main, byte[] mainExtra, byte[] extra) {
        return archive5(main, mainExtra, extra, vint(0));
    }
    private static byte[] archive5(byte[] main, byte[] mainExtra, byte[] extra, byte[] endFlags) {
        return join(new byte[] {'R','a','r','!',26,7,1,0},block5(1,0,main,new byte[0],mainExtra),file5(extra),
                block5(5,0,endFlags,new byte[0],new byte[0]));
    }
    private static RarArchive open(String name, byte[] data) throws IOException {
        Path path=directory.resolve(name+".rar"); Files.write(path,data); return new RarArchive(path.toFile());
    }
    private static void invalid(String name, byte[] bytes) {
        test(name, () -> {
            try (RarArchive archive=open(name,bytes)) {
                for (RarEntry entry:archive.entries()) if(entry.regular()) archive.extract(entry.index(),OutputStream.nullOutputStream());
            } catch (RarException expected) { require(expected.reason()==RarException.Reason.INVALID,"Expected INVALID, got "+expected);return; }
            throw new AssertionError("Accepted malformed header with a valid CRC");
        });
    }
    private static void optional(String name, byte[] bytes) {
        test(name, () -> {
            try (RarArchive archive=open(name,bytes)) {
                ByteArrayOutputStream output=new ByteArrayOutputStream();archive.extract(0,output);
                require(Arrays.equals(output.toByteArray(),PAYLOAD),"Optional metadata damaged payload");
            }
        });
    }
    private static void closeDuringOutput(RarArchive archive) throws IOException { archive.close(); }

    public static int run(Path root, Path output) throws Exception {
        directory=output; failures.clear(); passed=0;
        invalid("RAR4 salt cut",archive4(file4(0x400,new byte[0]),new byte[0]));
        optional("RAR4 extended time flags cut",archive4(file4(0x1000,new byte[0]),new byte[0]));
        optional("RAR4 extended time value cut",archive4(file4(0x1000,new byte[] {0, (byte)0x90}),new byte[0]));
        invalid("RAR4 short standalone comment",archive4(file4(0,new byte[0]),block4(0x75,0,new byte[0])));
        invalid("RAR5 main volume number cut",archive5(vint(2),new byte[0],new byte[0]));
        invalid("RAR5 main locator flags cut",archive5(vint(0),extra(1,new byte[0]),new byte[0]));
        invalid("RAR5 main quick-open offset cut",archive5(vint(0),extra(1,vint(1)),new byte[0]));
        invalid("RAR5 main recovery offset cut",archive5(vint(0),extra(1,vint(2)),new byte[0]));
        invalid("RAR5 archive metadata flags cut",archive5(vint(0),extra(2,new byte[0]),new byte[0]));
        invalid("RAR5 archive metadata name cut",archive5(vint(0),extra(2,join(vint(1),vint(12))),new byte[0]));
        invalid("RAR5 archive metadata time cut",archive5(vint(0),extra(2,vint(2)),new byte[0]));
        optional("RAR5 file time flags cut",archive5(vint(0),new byte[0],extra(3,new byte[0])));
        optional("RAR5 file Unix time cut",archive5(vint(0),new byte[0],extra(3,vint(3))));
        optional("RAR5 file Windows time cut",archive5(vint(0),new byte[0],extra(3,vint(2))));
        optional("RAR5 file version flags cut",archive5(vint(0),new byte[0],extra(4,new byte[0])));
        optional("RAR5 file version number cut",archive5(vint(0),new byte[0],extra(4,vint(0))));
        invalid("RAR5 redirection type cut",archive5(vint(0),new byte[0],extra(5,new byte[0])));
        invalid("RAR5 redirection target cut",archive5(vint(0),new byte[0],extra(5,join(vint(1),vint(0),vint(20)))));
        optional("RAR4 complete salt",archive4(file4(0x400,new byte[8]),new byte[0]));
        optional("RAR5 valid main locator with future trailing fields",archive5(vint(0),extra(1,join(vint(3),vint(0),vint(0),vint(9))),new byte[0]));
        optional("RAR5 valid archive metadata Unix time",archive5(vint(0),extra(2,join(vint(7),vint(1),new byte[]{65},word(123))),new byte[0]));
        optional("RAR5 valid archive metadata Windows time",archive5(vint(0),extra(2,join(vint(2),new byte[8])),new byte[0]));
        invalid("RAR5 archive metadata trailing bytes",archive5(vint(0),extra(2,join(vint(0),vint(1))),new byte[0]));
        optional("RAR5 unknown main extra",archive5(vint(0),extra(99,new byte[]{1,2,3}),new byte[0]));
        invalid("RAR5 malformed unknown main extra framing",archive5(vint(0),new byte[]{10,99},new byte[0]));
        optional("RAR5 unknown file hash is optional",archive5(vint(0),new byte[0],extra(2,vint(99))));
        optional("RAR5 complete empty end block defaults to no next volume",
                archive5(vint(0),new byte[0],new byte[0],new byte[0]));
        invalid("RAR5 nonempty incomplete end flags",
                archive5(vint(0),new byte[0],new byte[0],new byte[]{(byte)0x80}));
        test("RAR5 next-volume end flags remain explicit",()->{
            try(RarArchive archive=open("next-volume-end",archive5(vint(0),new byte[0],new byte[0],vint(1)))) {
                throw new AssertionError("Next volume accepted: "+archive.entries().size());
            } catch(RarException expected) {
                require(expected.reason()==RarException.Reason.VOLUMES,"Lost next-volume reason");
            }
        });
        test("RAR5 file version suffix preserves entry identity",()->{
            try(RarArchive archive=open("version",archive5(vint(0),new byte[0],extra(4,join(vint(0),vint(12)))))) {
                require(archive.entries().get(0).name().equals("a.png;12"),"Missing version suffix");
                archive.extract(0,OutputStream.nullOutputStream());
            }
        });
        test("RAR5 valid BLAKE2sp supersedes incorrect CRC32",()->{
            Blake2sp blake=new Blake2sp();blake.update(PAYLOAD,0,PAYLOAD.length);
            byte[] bytes=join(new byte[]{'R','a','r','!',26,7,1,0},block5(1,0,vint(0),new byte[0],new byte[0]),
                file5(2,extra(2,join(vint(0),blake.finish())),crc(PAYLOAD)^1),block5(5,0,vint(0),new byte[0],new byte[0]));
            try(RarArchive archive=open("hash-priority",bytes)){archive.extract(0,OutputStream.nullOutputStream());}
        });
        test("RAR5 old service SUBDATA size undercount retains next file",()->{
            byte[] bytes=join(new byte[]{'R','a','r','!',26,7,1,0},block5(1,0,vint(0),new byte[0],new byte[0]),
                file5(3,join(extra(7,new byte[0]),new byte[]{10}),crc(PAYLOAD)),file5(new byte[0]),block5(5,0,vint(0),new byte[0],new byte[0]));
            try(RarArchive archive=open("old-subdata",bytes)) {
                require(archive.entries().size()==1,"Service appeared as a file");archive.extract(0,OutputStream.nullOutputStream());
            }
        });
        for(byte[] broken:new byte[][]{new byte[0],new byte[]{0},new byte[]{0,(byte)0x80,65},new byte[]{0,0,0},new byte[]{0,(byte)0xaa,0,(byte)0xd8}}) {
            test("RAR4 malformed Unicode falls back to OEM "+Arrays.toString(broken),()->{
                byte[] name=join("a.png".getBytes(StandardCharsets.UTF_8),new byte[]{0},broken);
                try(RarArchive archive=open("unicode-fallback",archive4(file4(0x200,new byte[0],name),new byte[0]))) {
                    require(archive.entries().get(0).name().equals("a.png"),"Fallback name changed");
                    archive.extract(0,OutputStream.nullOutputStream());
                }
            });
        }
        test("RAR4 owner data does not count as a second header",()->{
            byte[] owner=block4(0x77,0x8000,join(word(0),new byte[]{1,1,0,0,0,0,0}));
            Path path=directory.resolve("owner-count.rar");Files.write(path,archive4(file4(0,new byte[0]),owner));
            RarLimits limits=new RarLimits(1<<20,1<<20,1<<20,4,64,1024,64,1<<20);
            try(RarArchive archive=new RarArchive(path.toFile(),limits,()->false)){archive.extract(0,OutputStream.nullOutputStream());}
        });
        test("RAR4 owner extension shares the single header budget",()->{
            byte[] owner=join(block4(0x77,0x8000,join(word(40),new byte[]{1,1,0,40,0,0,0})),new byte[40]);
            byte[] checksum=ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short)crc(Arrays.copyOfRange(owner,2,owner.length))).array();
            owner[0]=checksum[0];owner[1]=checksum[1];
            Path path=directory.resolve("owner-limit.rar");Files.write(path,archive4(file4(0,new byte[0]),owner));
            RarLimits limits=new RarLimits(1<<20,1<<20,1<<20,4,50,1024,50,1<<20);
            try(RarArchive archive=new RarArchive(path.toFile(),limits,()->false)) {
                throw new AssertionError("Oversized owner extension accepted: "+archive.entries().size());
            }catch(RarException expected){require(expected.reason()==RarException.Reason.LIMIT,"Wrong limit reason");}
        });
        for(String sample:new String[]{"legacy15-normal.rar","legacy15-solid.rar","legacy20-audio.rar","legacy20-solid.rar","ppmd-lorem.rar","ppmd-solid.rar","filter4-solid-e8.rar","modern5-solid.rar","modern5-normal.rar"}) {
            test(sample+" cancellation sweep and sink failures reset state",()->{
                java.util.concurrent.atomic.AtomicInteger polls=new java.util.concurrent.atomic.AtomicInteger();
                int[] cancelAt={Integer.MAX_VALUE};
                try(RarArchive archive=new RarArchive(root.resolve("third_party/rars-java/testdata/"+sample).toFile(),RarLimits.DEFAULT,()->polls.incrementAndGet()>=cancelAt[0])) {
                    int last=archive.entries().size()-1;
                    ByteArrayOutputStream baseline=new ByteArrayOutputStream();archive.extract(last,baseline);
                    for(int point:new int[]{1,3,9,27,81,243,729}) {
                        polls.set(0);cancelAt[0]=point;
                        try{archive.extract(last,OutputStream.nullOutputStream());}catch(java.util.concurrent.CancellationException expected){/* canceled */}
                        cancelAt[0]=Integer.MAX_VALUE;
                        ByteArrayOutputStream retry=new ByteArrayOutputStream();archive.extract(last,retry);
                        require(Arrays.equals(baseline.toByteArray(),retry.toByteArray()),"Cancellation poisoned retry at "+point);
                    }
                    for(boolean runtime:new boolean[]{false,true}) {
                        IOException io=new IOException("sink");IllegalStateException unchecked=new IllegalStateException("sink");
                        try {
                            archive.extract(last,new OutputStream(){
                                @Override public void write(int b) throws IOException{if(runtime)throw unchecked;throw io;}
                                @Override public void write(byte[] b,int off,int len) throws IOException{write(0);}
                            });throw new AssertionError("Sink failure lost");
                        }catch(IOException failure){require(failure==io,"Wrong I/O exception");}
                        catch(IllegalStateException failure){require(failure==unchecked,"Wrong runtime exception");}
                        ByteArrayOutputStream retry=new ByteArrayOutputStream();archive.extract(last,retry);
                        require(Arrays.equals(baseline.toByteArray(),retry.toByteArray()),"Sink failure poisoned retry");
                    }
                }
            });
        }

        test("reentrant extraction is refused and leaves outer extraction valid",()->{
            try(RarArchive archive=open("reenter",archive5(vint(0),new byte[0],new byte[0]))) {
                ByteArrayOutputStream sink=new ByteArrayOutputStream();
                archive.extract(0,new OutputStream(){
                    @Override public void write(int b) throws IOException {write(new byte[]{(byte)b},0,1);}
                    @Override public void write(byte[] b,int off,int len) throws IOException {
                        try {archive.extract(0,OutputStream.nullOutputStream());throw new AssertionError("Nested extract accepted");}
                        catch(IOException expected) {sink.write(b,off,len);}
                    }
                });
                require(Arrays.equals(PAYLOAD,sink.toByteArray()),"Outer bytes changed");
            }
        });
        test("close from sink is refused without poisoning outer extraction",()->{
            try(RarArchive archive=new RarArchive(root.resolve("testdata/comics/reader5.cbr").toFile())) {
                ByteArrayOutputStream sink=new ByteArrayOutputStream();
                archive.extract(0,new OutputStream(){
                    @Override public void write(int b) throws IOException {write(new byte[]{(byte)b},0,1);}
                    @Override public void write(byte[] b,int off,int len) throws IOException {
                        try {closeDuringOutput(archive);throw new AssertionError("Close accepted during extract");}
                        catch(IOException expected) {sink.write(b,off,len);}
                    }
                });
                require(Arrays.equals(Files.readAllBytes(root.resolve("testdata/comics/pages/1.png")),sink.toByteArray()),"Outer bytes changed");
            }
        });
        test("BitInput random widths match reference at byte/block boundaries",()->{
            Random random=new Random(84741);
            for(int length=1;length<256;length++) {
                byte[] bytes=new byte[length];random.nextBytes(bytes);
                for(int cut=0;cut<8;cut++) {
                    int size=length*8-cut,position=0;BitInput input=new BitInput(new ByteArrayInputStream(bytes),size);
                    while(position<size) {
                        int width=Math.min(size-position,1+random.nextInt(31));int expected=0;
                        for(int j=0;j<width;j++){int bit=position+j;expected=(expected<<1)|((bytes[bit/8]>>>(7-bit%8))&1);}
                        require(input.peek(width)==expected && input.bits(width)==expected,"Bit mismatch");position+=width;
                    }
                }
            }
        });
        if(!failures.isEmpty())throw new AssertionError("Adversarial failures ("+failures.size()+"): "+String.join("; ",failures));
        return passed;
    }
    public static void main(String[] args) throws Exception { System.out.println("RESULT "+run(Path.of(args[0]),Path.of(args[1]))+" adversarial passed"); }
}
