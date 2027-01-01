package com.example.platform.sandbox.worker.api;

import java.io.IOException;
import java.util.Collections;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Reject unauthenticated requests before MVC can deserialize submitted code. */
@Component
final class SandboxRequestFilter extends OncePerRequestFilter {
    private final SandboxWorkerController worker;

    SandboxRequestFilter(SandboxWorkerController worker) {
        this.worker = worker;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())) {
            HttpHeaders headers = new HttpHeaders();
            for (String key : new String[] {HttpHeaders.AUTHORIZATION, "X-Sandbox-Role"}) {
                headers.addAll(key, Collections.list(request.getHeaders(key)));
            }
            if (!worker.authorized(headers)) {
                response.setStatus(403);
                return;
            }
            if (request.getContentLengthLong() < 0 || request.getContentLengthLong() > 512 * 1024) {
                response.setStatus(413);
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
