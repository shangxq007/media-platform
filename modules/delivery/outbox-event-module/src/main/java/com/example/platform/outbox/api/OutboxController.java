package com.example.platform.outbox.api;

import com.example.platform.outbox.app.OutboxEventService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Global operational reads only. The dispatcher owns claims, retries and quarantine. */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "app.outbox.dispatcher-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxController {
    private final OutboxEventService service;

    public OutboxController(OutboxEventService service) {
        this.service = service;
    }

    private static void requirePlatformAdministrator(HttpServletRequest request) {
        if (!Boolean.TRUE.equals(request.getAttribute("identity.platformAdministrator"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    @GetMapping("/internal/outbox/events")
    public List<Map<String, Object>> getOutboxEvents(@RequestParam(defaultValue = "20") int limit,
                                                     HttpServletRequest caller) {
        return recent(limit, caller);
    }

    @GetMapping("/outbox/overview")
    public Map<String, Object> overview(HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        return service.overview();
    }

    @GetMapping("/outbox/recent")
    public List<Map<String, Object>> recent(@RequestParam(defaultValue = "20") int limit,
                                            HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        return service.recent(Math.clamp(limit, 1, 200));
    }

    @GetMapping("/outbox/failed")
    public List<Map<String, Object>> failedEvents(@RequestParam(defaultValue = "50") int limit,
                                                  HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        return service.failedEvents(Math.clamp(limit, 1, 200));
    }

    @GetMapping("/outbox/dead-letter")
    public List<Map<String, Object>> deadLetterEvents(@RequestParam(defaultValue = "50") int limit,
                                                      HttpServletRequest caller) {
        requirePlatformAdministrator(caller);
        return service.deadLetterEvents(Math.clamp(limit, 1, 200));
    }
}
