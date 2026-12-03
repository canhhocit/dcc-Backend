package com.dcc.auth.security;

import com.dcc.common.api.ApiResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Component
@ConditionalOnBean(JwtTokenService.class)
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthFilter extends OncePerRequestFilter {

    private final JwtTokenService jwtTokenService;
    private final ObjectMapper objectMapper;
    private final boolean authEnabled;

    public AuthFilter(
            JwtTokenService jwtTokenService,
            ObjectMapper objectMapper,
            @Value("${dcc.auth.enabled:true}") boolean authEnabled
    ) {
        this.jwtTokenService = jwtTokenService;
        this.objectMapper = objectMapper;
        this.authEnabled = authEnabled;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!authEnabled
                || "OPTIONS".equalsIgnoreCase(request.getMethod())
                || path == null
                || !path.startsWith("/api/")
                || isPublicAuthPath(path)) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = extractToken(request);
        UserPrincipal principal = jwtTokenService.verify(token);
        if (principal == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(objectMapper.writeValueAsString(
                    ApiResponse.error("UNAUTHORIZED", "Authentication required")));
            return;
        }

        if (!principal.isAdmin() && isLocalHostRestricted(path, request.getParameter("envId"))) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(objectMapper.writeValueAsString(
                    ApiResponse.error("LOCAL_ACCESS_DENIED",
                            "Local host access is restricted to administrators. Select a remote SSH server.")));
            return;
        }

        AuthContext.set(principal);
        try {
            filterChain.doFilter(request, response);
        } finally {
            AuthContext.clear();
        }
    }

    private static boolean isPublicAuthPath(String path) {
        return "/api/v1/auth/login".equals(path)
                || "/api/v1/auth/register".equals(path)
                || "/api/auth/login".equals(path)
                || "/api/auth/register".equals(path)
                || "/api/v1/portal-analytics/collect".equals(path)
                || "/api/v1/portal-analytics/collect-api".equals(path)
                || "/api/v1/system/portal-site".equals(path);
    }

    private static String extractToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7).trim();
        }
        String queryToken = request.getParameter("token");
        return queryToken == null || queryToken.isBlank() ? null : queryToken.trim();
    }

    private static boolean isLocalHostRestricted(String path, String envId) {
        if ("/api/v1/system/health".equals(path) || "/api/system/health".equals(path)) {
            return false;
        }
        boolean targetsLocal = envId == null || envId.isBlank() || "local".equalsIgnoreCase(envId.trim());
        if (!targetsLocal) {
            return false;
        }
        return path.startsWith("/api/v1/system/")
                || path.startsWith("/api/v1/docker")
                || path.startsWith("/api/v1/containers")
                || path.startsWith("/api/v1/images")
                || path.startsWith("/api/v1/volumes")
                || path.startsWith("/api/v1/logs");
    }
}
