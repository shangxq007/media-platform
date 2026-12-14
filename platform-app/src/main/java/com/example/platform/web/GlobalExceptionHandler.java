package com.example.platform.web;

import com.example.platform.observability.monitoring.SentryMonitoringService;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.ConfigurableErrorCode;
import com.example.platform.shared.web.PlatformException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;

/**
 * Global exception handler returning ProblemDetail with errorCode + message + details.
 * Uses the error code carried by each exception, including its i18n behavior.
 * Also captures exceptions via Sentry for monitoring.
 */
@RestControllerAdvice
@Order(0)
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final Optional<SentryMonitoringService> sentryMonitoringService;

    public GlobalExceptionHandler(Optional<SentryMonitoringService> sentryMonitoringService) {
        this.sentryMonitoringService = sentryMonitoringService;
    }

    @ExceptionHandler({NoHandlerFoundException.class, org.springframework.web.servlet.resource.NoResourceFoundException.class,
            org.springdoc.api.OpenApiResourceNotFoundException.class})
    public ProblemDetail handleNoHandler(Exception ex, HttpServletRequest request) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Resource not found");
        problem.setTitle("Not Found");
        problem.setType(URI.create("https://example.com/problems/NOT_FOUND"));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", "NOT_FOUND");
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        return problem;
    }

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public org.springframework.http.ResponseEntity<ProblemDetail> handleUnsupportedMethod(
            org.springframework.web.HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.METHOD_NOT_ALLOWED, "Request method is not supported");
        problem.setTitle("Method Not Allowed");
        problem.setType(URI.create("https://example.com/problems/METHOD_NOT_ALLOWED"));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", "METHOD_NOT_ALLOWED");
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        var response = org.springframework.http.ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        if (ex.getSupportedHttpMethods() != null) response.allow(ex.getSupportedHttpMethods().toArray(org.springframework.http.HttpMethod[]::new));
        return response.body(problem);
    }

    @ExceptionHandler(PlatformException.class)
    public ProblemDetail handlePlatform(PlatformException ex, HttpServletRequest request) {
        var code = ex.getErrorCode();
        String message = ex.getLocalizedMessage();

        if (code instanceof ConfigurableErrorCode cce) {
            message = cce.message(getLocale(request));
        }

        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(code.status()), message);
        problem.setTitle(code.title());
        problem.setType(URI.create("https://example.com/problems/" + code.code()));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", code.code());
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());

        if (ex.getDetails() != null && !ex.getDetails().isEmpty()) {
            problem.setProperty("details", ex.getDetails());
        }

        return problem;
    }

    @ExceptionHandler(com.example.platform.identity.api.authorization.AuthorizationDeniedException.class)
    public ProblemDetail handleAuthorizationDenied(
            com.example.platform.identity.api.authorization.AuthorizationDeniedException ex,
            HttpServletRequest request) {
        return timelineProblem(HttpStatus.FORBIDDEN, "SECURITY-403-001", ex.getMessage(), request);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class, org.springframework.web.bind.ServletRequestBindingException.class})
    public ProblemDetail handleValidation(Exception ex, HttpServletRequest request) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setTitle(CommonErrorCode.INVALID_REQUEST.title());
        problem.setType(URI.create("https://example.com/problems/" + CommonErrorCode.INVALID_REQUEST.code()));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", CommonErrorCode.INVALID_REQUEST.code());
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        return problem;
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleInvalidParameter(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex,
            HttpServletRequest request) {
        // Request conversion errors are caller input. Keep converter internals out of the response.
        return handleValidation(new IllegalArgumentException("Invalid parameter: " + ex.getName()), request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex, HttpServletRequest request) {
        captureSentry(ex, "IllegalArgumentException");
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setTitle(CommonErrorCode.INVALID_REQUEST.title());
        problem.setType(URI.create("https://example.com/problems/" + CommonErrorCode.INVALID_REQUEST.code()));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", CommonErrorCode.INVALID_REQUEST.code());
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        return problem;
    }

    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail handleIllegalState(IllegalStateException ex, HttpServletRequest request) {
        captureSentry(ex, "IllegalStateException");
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error");
        problem.setTitle(CommonErrorCode.INTERNAL_ERROR.title());
        problem.setType(URI.create(
                "https://example.com/problems/" + CommonErrorCode.INTERNAL_ERROR.code()));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", CommonErrorCode.INTERNAL_ERROR.code());
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        return problem;
    }

    @ExceptionHandler({
            com.example.platform.timeline.version.TimelineConflictException.class,
            com.example.platform.timeline.api.review.ReviewConflictException.class,
            com.example.platform.timeline.api.revision.TimelineRevisionCommandConflictException.class
    })
    public ProblemDetail handleTimelineConflict(
            RuntimeException ex, HttpServletRequest request) {
        return timelineProblem(
                HttpStatus.CONFLICT, "TIMELINE_CONFLICT", ex.getMessage(), request);
    }

    @ExceptionHandler(com.example.platform.timeline.api.composition.TimelineCanonicalRejectionException.class)
    public ProblemDetail handleTimelineCanonicalRejection(
            com.example.platform.timeline.api.composition.TimelineCanonicalRejectionException ex,
            HttpServletRequest request) {
        ProblemDetail problem = timelineProblem(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "TIMELINE_CANONICAL_REJECTED",
                ex.getMessage(),
                request);
        problem.setProperty("diagnostics", java.util.stream.Stream.concat(
                        ex.diagnostics().stream().map(diagnostic -> java.util.Map.of(
                                "code", diagnostic.code().name(),
                                "message", diagnostic.message())),
                        ex.adapterDiagnostics().stream().map(diagnostic -> java.util.Map.of(
                                "code", diagnostic.code().name(),
                                "message", diagnostic.message())))
                .toList());
        return problem;
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ProblemDetail handleResponseStatus(
            ResponseStatusException ex, HttpServletRequest request) {
        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode().value());
        String code = switch (status) {
            case UNAUTHORIZED -> "UNAUTHENTICATED";
            case FORBIDDEN -> "FORBIDDEN";
            case NOT_FOUND -> "NOT_FOUND";
            default -> "HTTP_" + status.value();
        };
        return timelineProblem(status, code,
                ex.getReason() == null ? status.getReasonPhrase() : ex.getReason(), request);
    }

    @ExceptionHandler(SecurityException.class)
    public ProblemDetail handleSecurity(SecurityException ex, HttpServletRequest request) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "Access denied");
        problem.setTitle("Forbidden");
        problem.setType(URI.create("https://example.com/problems/FORBIDDEN"));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", "FORBIDDEN");
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        return problem;
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(org.springframework.security.access.AccessDeniedException ex,
            HttpServletRequest request) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "Access denied");
        problem.setTitle("Forbidden");
        problem.setType(URI.create("https://example.com/problems/FORBIDDEN"));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", "FORBIDDEN");
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        return problem;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnknown(Exception ex, HttpServletRequest request) {
        captureSentry(ex, ex.getClass().getSimpleName());
        log.error("Unhandled exception: {}", ex.getMessage(), ex);
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error");
        problem.setTitle(CommonErrorCode.INTERNAL_ERROR.title());
        problem.setType(URI.create("https://example.com/problems/" + CommonErrorCode.INTERNAL_ERROR.code()));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", CommonErrorCode.INTERNAL_ERROR.code());
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        return problem;
    }

    private void captureSentry(Exception ex, String type) {
        sentryMonitoringService.ifPresent(s -> s.captureException(ex, Map.of(
                "type", type,
                "module", "api"
        )));
    }

    private static ProblemDetail timelineProblem(
            HttpStatus status, String errorCode, String detail,
            HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                status, detail == null ? status.getReasonPhrase() : detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setType(URI.create("https://example.com/problems/" + errorCode));
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("errorCode", errorCode);
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("timestamp", OffsetDateTime.now().toString());
        return problem;
    }

    private String getLocale(HttpServletRequest request) {
        String lang = request.getHeader("Accept-Language");
        if (lang != null && lang.startsWith("zh")) return "zh";
        return "en";
    }
}
