package com.example.platform.ai.api;

import com.example.platform.ai.api.dto.ChatRequestDto;
import com.example.platform.ai.api.dto.ChatResponseDto;
import com.example.platform.ai.api.dto.GenerateScriptRequestDto;
import com.example.platform.ai.api.dto.GenerateScriptResponseDto;
import com.example.platform.ai.app.AiGatewayService;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/ai")
public class AiController {
    private final AiGatewayService service;

    public AiController(AiGatewayService service) {
        this.service = service;
    }

    @ExceptionHandler(AiCapabilityUnavailable.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String, String> unavailable(AiCapabilityUnavailable failure) {
        return failure.outcomeUnknown()
                ? Map.of("code", AiCapabilityUnavailable.CODE, "outcome", "UNKNOWN")
                : Map.of("code", AiCapabilityUnavailable.CODE);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail malformedChat(HttpMessageNotReadableException failure, HandlerMethod handler) {
        if (!handler.getMethod().getName().equals("chat")) throw failure;
        return ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Invalid chat request");
    }

    @PostMapping("/chat")
    public ChatResponseDto chat(@Valid @RequestBody ChatRequestDto request) {
        var result = service.chat(request.capability(), request.prompt());
        return new ChatResponseDto(null, null, result.content());
    }

    @PostMapping("/generate-script")
    public GenerateScriptResponseDto generateScript(@Valid @RequestBody GenerateScriptRequestDto request) {
        var result = service.generateScript(request.prompt(), request.profile());
        return new GenerateScriptResponseDto(
                result.scriptContent(),
                null,
                result.tokensUsed(),
                result.generatedAt());
    }
}
