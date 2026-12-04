package com.example.platform.config.artifact;

import com.example.platform.sandbox.LocalSandboxProcess;
import com.example.platform.sandbox.SandboxCancellation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Keep container ticks and decoded block starts separately when one tick spans multiple PCM samples. */
final class DecodedAudioClock {
    private static final Pattern BLOCK = Pattern.compile(" n:(\\d+) pts:(-?\\d+) .*? rate:(\\d+) nb_samples:(\\d+)");
    private DecodedAudioClock() {}

    static void attach(Path workspace,Path source,JsonNode raw,JsonNode frames) {
        int rate=raw.path("sample_rate").asInt(0);
        int index=raw.path("index").asInt(-1);
        if (rate<1 || index<0 || !(raw instanceof ObjectNode stream)) return;
        var blocks=new ArrayList<ObjectNode>();
        for (var frame:frames) if (frame.path("stream_index").asInt(-1)==index && frame instanceof ObjectNode block) blocks.add(block);
        if (blocks.isEmpty()) return;
        if (("1/"+rate).equals(raw.path("time_base").asText())) {
            for (var block:blocks) if (block.path("pts").isIntegralNumber()) block.put("sample_pts",block.get("pts").longValue());
            return;
        }
        stream.put("unverifiedSampleClock",true);
        if (blocks.size()>65536) return;
        var args=List.of("ffmpeg","-hide_banner","-nostdin","-nostats","-v","info","-copyts","-protocol_whitelist","file,pipe",
                "-max_alloc","67108864","-threads","2","-i",source.toString(),"-map","0:"+index,"-af","ashowinfo","-f","null","-");
        try {
            var result=LocalSandboxProcess.execute(args,workspace,workspace,Set.of(source),Map.of("PATH","/usr/bin:/bin","LANG","C","LC_ALL","C"),
                    Duration.ofSeconds(15),2*1024*1024,SandboxCancellation.never());
            if (result.failure().isPresent() || result.exitCode().orElse(-1)!=0 || result.stderr().truncated()) return;
            var positions=new ArrayList<Long>();
            for (String line:result.stderr().utf8().lines().filter(l->l.startsWith("[Parsed_ashowinfo_")).toList()) {
                var m=BLOCK.matcher(line);
                if (!m.find() || positions.size()>=blocks.size() || Integer.parseInt(m.group(1))!=positions.size()
                        || Integer.parseInt(m.group(3))!=rate
                        || Long.parseLong(m.group(4))!=blocks.get(positions.size()).path("nb_samples").asLong(-1)) return;
                positions.add(Long.parseLong(m.group(2)));
            }
            if (positions.size()!=blocks.size()) return;
            for(int i=0;i<blocks.size();i++) blocks.get(i).put("sample_pts",positions.get(i));
            stream.remove("unverifiedSampleClock");
        } catch(IOException | NumberFormatException unavailable) {
            // The original and its coarse declarations remain inspectable.
        }
    }
}
