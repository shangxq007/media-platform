package com.example.platform.web.render;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Optional workstation text adapter. Only a literal loopback socket receives bounded text and typed options. */
@Component
public class LocalProposalInference {
    public record Answer(String action,BigDecimal value,String promptDigest,long elapsedMillis,Integer inputTokens,Integer outputTokens) {}
    static final int TEMPERATURE=0, TOKEN_LIMIT=1500;
    static Integer count(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToInt() && value.intValue()>=0 ? value.intValue() : null;
    }
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER)
            .proxy(new ProxySelector() {
                public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                public void connectFailed(URI uri,SocketAddress address,java.io.IOException failure) {}
            }).build();
    private final ObjectMapper json;
    private final boolean enabled;
    private final String model;
    private final URI endpoint;
    public LocalProposalInference(ObjectMapper json,@Value("${platform.proposals.local-inference.enabled:false}") boolean enabled,
            @Value("${platform.proposals.local-inference.model:qwen3:0.6b}") String model,
            @Value("${platform.proposals.local-inference.port:11434}") int port) {
        this.json=json; this.enabled=enabled; this.model=model;
        if (port<1 || port>65535) throw new IllegalArgumentException("Invalid local inference port");
        endpoint=URI.create("http://127.0.0.1:"+port+"/api/chat");
    }
    public Answer infer(String prompt,List<String> operations) {
        if (!enabled) throw unavailable();
        var options=new ArrayList<>(operations);
        options.add("需要澄清"); options.add("不支持");
        var format=outputFormat(options);
        var settings=Map.of("temperature",TEMPERATURE,"num_predict",TOKEN_LIMIT);
        String template=
                "你负责提取一项编辑任务。输出 JSON。操作必须从此列表中选一个："+String.join("，",options)+"。最后一个羽化 / 末帧羽化 对应最后羽化关键帧。时间线切分指剪开镜头。没有明确对象或修改要求时选需要澄清。要求无法完成的效果时选不支持。用户说要保持的参数不是目标。数值复制用户要求的百分数或秒数。";
        var promptDigest=com.example.platform.operation.application.CreativeRecipeDefinition.digest(
                List.of("proposal",template,options,TEMPERATURE,TOKEN_LIMIT));
        var request=Map.of("model",model,"stream",false,"think",false,"options",settings,
                "format",format,"messages",List.of(Map.of("role","system","content",template),
                Map.of("role","user","content",prompt)));
        long start=System.nanoTime();
        try {
            var reply=http.send(HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(90)).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(request))).build(),HttpResponse.BodyHandlers.ofString());
            if (reply.statusCode()!=200 || reply.body().length()>131072) throw unavailable();
            var data=json.readTree(reply.body());
            if (!data.path("done").asBoolean() || !model.equals(data.path("model").asText())) throw unavailable();
            // Compare the decimal actually proposed, even when a double would round to the requested point.
            JsonNode answer=json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(data.path("message").path("content").asText());
            var action=answer.path("操作").asText();
            if (!options.contains(action)) throw unavailable();
            return new Answer(action,answer.path("数值").isNumber()?answer.get("数值").decimalValue():null,promptDigest,
                    (System.nanoTime()-start)/1000000,count(data.path("prompt_eval_count")),count(data.path("eval_count")));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw unavailable();
        } catch (java.io.IOException failure) { throw unavailable(); }
    }
    static Map<String,Object> outputFormat(List<String> choices) {
        // The local decoder emits properties sequentially. Resolve the intended operation before its quantity.
        var properties=new LinkedHashMap<String,Object>();
        properties.put("操作",Map.of("type","string","enum",choices));
        properties.put("数值",Map.of("type",List.of("number","null")));
        return Map.of("type","object","properties",properties,"required",List.of("操作","数值"));
    }
    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Local inference unavailable; the proposal draft is still available");
    }
}
