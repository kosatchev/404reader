/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/** Out-of-process corpus/fuzz worker. A row is always logged before entering untrusted input. */
public final class RarAuditProbe {
    private record Expected(String name, long size, String sha) {}
    private static String decode(String value) {return new String(Base64.getDecoder().decode(value),StandardCharsets.UTF_8);}
    private static String hex(byte[] bytes) {
        StringBuilder result=new StringBuilder();for(byte b:bytes)result.append(String.format(Locale.ROOT,"%02x",b&255));return result.toString();
    }
    private static final class Budget extends IOException { private static final long serialVersionUID=1L; }
    private static String extract(RarArchive archive,int index,long maximum) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");long[] bytes={0};
        archive.extract(index,new OutputStream(){
            @Override public void write(int value) throws IOException {write(new byte[]{(byte)value},0,1);}
            @Override public void write(byte[] data,int offset,int count) throws IOException {
                if(count>maximum-bytes[0])throw new Budget();bytes[0]+=count;digest.update(data,offset,count);
            }
        });
        if(bytes[0]!=archive.entries().get(index).size())throw new AssertionError("Size mismatch");
        return hex(digest.digest());
    }
    public static void main(String[] args) throws Exception {
        int ok=0,rejected=0,bugs=0;
        for(String line:Files.readAllLines(Path.of(args[0]))) {
            String[] fields=line.split("\t",-1);String mode=fields[0],id=fields[1];
            System.out.println("CASE\t"+id);System.out.flush();
            AtomicInteger polls=new AtomicInteger();
            RarLimits limits=mode.equals("P")?RarLimits.DEFAULT:
                new RarLimits(8<<20,512<<10,2<<20,1000,64<<10,512<<10,8192,16<<20);
            try(RarArchive archive=new RarArchive(new File(decode(fields[2])),limits,()->polls.incrementAndGet()>50000)) {
                Map<String,Expected> expected=new LinkedHashMap<>();
                if(fields.length>3 && !fields[3].isEmpty())for(String item:fields[3].split(";")) {
                    String[] parts=item.split(",");String name=decode(parts[0]);expected.put(name,new Expected(name,Long.parseLong(parts[1]),parts[2]));
                }
                List<Integer> entries=new ArrayList<>();
                for(RarEntry entry:archive.entries())if(entry.regular())entries.add(entry.index());
                if(mode.equals("P"))require(entries.size()==expected.size(),"Regular entry count differs");
                Map<Integer,String> fresh=new HashMap<>();
                List<Integer> order=new ArrayList<>(entries);
                if(mode.equals("P")) {
                    Collections.reverse(order);order.addAll(entries);
                    List<Integer> random=new ArrayList<>(entries);Collections.shuffle(random,new Random(404));order.addAll(random);
                }
                for(int index:order) {
                    RarEntry entry=archive.entries().get(index);String hash=extract(archive,index,mode.equals("P")?4L<<20:512L<<10);
                    Expected value=expected.get(entry.name().replace('\\','/'));
                    if(mode.equals("P")) {
                        require(value!=null,"Unexpected name "+entry.name());
                        require(value.size==entry.size()&&value.sha.equals(hash),"Oracle mismatch: "+entry.name());
                    } else if(value!=null)require(value.sha.equals(hash),"Mutation produced different bytes with accepted checksum");
                    String before=fresh.put(index,hash);require(before==null||before.equals(hash),"Seek-dependent output");
                }
                require(!mode.equals("E"),"Expected explicit unsupported refusal");
                ok++;System.out.println("OK\t"+id+"\t"+entries.size());
            } catch(RarException | CancellationException expected) {
                if(mode.equals("P")) {bugs++;System.out.println("REJECTED_POSITIVE\t"+id+"\t"+expected);}
                else if(mode.equals("E") && (!(expected instanceof RarException rar) || rar.reason()!=RarException.Reason.UNSUPPORTED)) {
                    bugs++;System.out.println("WRONG_REFUSAL\t"+id+"\t"+expected);
                }
                else {rejected++;System.out.println("REJECT\t"+id+"\t"+expected);}
            } catch(Throwable failure) {
                bugs++;System.out.println("BUG\t"+id+"\t"+failure);failure.printStackTrace(System.out);
            }
        }
        System.out.println("AUDIT_RESULT\t"+ok+"\t"+rejected+"\t"+bugs);
        if(bugs!=0)System.exit(1);
    }
    private static void require(boolean value,String message) {if(!value)throw new AssertionError(message);}
}
