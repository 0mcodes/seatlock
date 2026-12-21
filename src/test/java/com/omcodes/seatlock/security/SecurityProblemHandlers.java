package com.omcodes.seatlock.security;

import com.omcodes.seatlock.common.web.CorrelationIdFilter;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import java.io.IOException;

public class SecurityProblemHandlers implements AuthenticationEntryPoint,AccessDeniedHandler {
    private final BearerTokenAuthenticationEntryPoint bearer = new BearerTokenAuthenticationEntryPoint();

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException exception) throws IOException, ServletException {
        bearer.commence(request, response, exception);
        write(response, 401, "unauthorized", "Authentication required",
                "A valid access token is required.");
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException exception) throws IOException, ServletException {
        write(response, 403, "forbidden", "Forbidden",
                "You do not have permission to perform this action.");
    }

    private void write(HttpServletResponse response, int status, String slug, String title, String detail)
            throws IOException {
        String traceId = MDC.get(CorrelationIdFilter.MDC_KEY);
        String json = "{\"type\":\"https://seatlock.dev/problems/" + slug + "\""
                + ",\"title\":\"" + title + "\""
                + ",\"status\":" + status
                + ",\"detail\":\"" + detail + "\""
                + (traceId == null ? "" : ",\"traceId\":\"" + traceId + "\"")
                + "}";
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(json);
    }
}
