package com.example.platform.config.artifact;

import com.example.platform.artifact.contract.SourceColorSignal;
import com.example.platform.sandbox.LocalSandboxProcess;
import com.example.platform.sandbox.SandboxCancellation;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/** Reads superficial MP4 boxes without touching media payloads. The elementary SPS is inspected independently. */
final class AvcColorSignals {
    private AvcColorSignals() {}
    private record Box(String name,long data,long end) {}
    private static List<Box> boxes(RandomAccessFile f,long start,long end) throws IOException {
        var result=new ArrayList<Box>();
        while(start+8<=end && result.size()<4096) {
            f.seek(start);
            long length=Integer.toUnsignedLong(f.readInt());
            String name=fourCC(f);
            if(length==1)length=f.readLong();
            if(length==0)length=end-start;
            if(length<f.getFilePointer()-start || length>end-start)return List.of();
            result.add(new Box(name,f.getFilePointer(),start+length)); start+=length;
        }
        return start==end ? result : List.of();
    }
    private static String fourCC(RandomAccessFile f) throws IOException {
        byte[] code=new byte[4]; f.readFully(code);
        return new String(code,java.nio.charset.StandardCharsets.ISO_8859_1);
    }
    private static Optional<Box> child(RandomAccessFile f,Box box,String name) throws IOException {
        return boxes(f,box.data,box.end).stream().filter(c->c.name.equals(name)).findFirst();
    }
    static SourceColorSignal container(Path source,long trackId) throws IOException {
        try(var f=new RandomAccessFile(source.toFile(),"r")) {
            var root=new Box("",0,f.length());
            var moov=child(f,root,"moov");
            if(moov.isEmpty())return null;
            for(var track:boxes(f,moov.get().data,moov.get().end)) {
                if(!track.name.equals("trak"))continue;
                var header=child(f,track,"tkhd");
                if(header.isEmpty() || header.get().end-header.get().data<32)continue;
                f.seek(header.get().data);int version=f.readUnsignedByte();
                f.seek(header.get().data+(version==1 ? 20 : 12));
                if(Integer.toUnsignedLong(f.readInt())!=trackId)continue;
                var parent=track;
                for(var name:List.of("mdia","minf","stbl","stsd")) {
                    var next=child(f,parent,name);if(next.isEmpty())return null;parent=next.get();
                }
                for(var entry:boxes(f,parent.data+8,parent.end)) {
                    if(!Set.of("avc1","avc3").contains(entry.name))continue;
                    for(var box:boxes(f,entry.data+78,entry.end)) {
                        if(!box.name.equals("colr") || box.end-box.data<10)continue;
                        f.seek(box.data);String form=fourCC(f);
                        if(!form.equals("nclx") && !form.equals("nclc"))continue;
                        var prim=code(f.readUnsignedShort()); var transfer=code(f.readUnsignedShort());var matrix=code(f.readUnsignedShort());
                        Integer full=form.equals("nclx")&&f.getFilePointer()<box.end ? f.readUnsignedByte()>>>7 : null;
                        return new SourceColorSignal(full,matrix,prim,transfer);
                    }
                }
            }
        }
        return null;
    }
    private static Integer code(int value) {return value==2 ? null : value;}
    static SourceColorSignal elementary(Path workspace,Path source,int index) throws IOException {
        var r=LocalSandboxProcess.execute(List.of("ffmpeg","-hide_banner","-nostdin","-loglevel","info","-protocol_whitelist","file,pipe",
                "-i",source.toString(),"-map","0:"+index,"-c:v","copy","-bsf:v","trace_headers","-frames:v","0","-f","null","-"),
                workspace,workspace,Set.of(source),Map.of("PATH","/usr/bin:/bin","LANG","C","LC_ALL","C"),
                Duration.ofSeconds(8),262144,SandboxCancellation.never());
        if(r.failure().isPresent() || r.exitCode().orElse(-1)!=0 || r.stderr().truncated())return null;
        var text=r.stderr().utf8();
        return new SourceColorSignal(value(text,"video_full_range_flag"),value(text,"matrix_coefficients"),
                value(text,"colour_primaries"),value(text,"transfer_characteristics"));
    }
    private static Integer value(String text,String name) {
        var m=Pattern.compile("(?m)\\b"+name+"\\s+[01]+ = (\\d+)\\s*$").matcher(text);
        return m.find()?code(Integer.parseInt(m.group(1))):null;
    }
}
