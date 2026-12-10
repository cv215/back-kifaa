package com.kifaa.identityaccess.security;

import com.kifaa.shared.config.KifaaProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Limitation de débit par IP, fenêtre fixe d'une minute. Limite plus stricte sur /api/v1/auth.
 * Implémentation mémoire : valable pour une instance unique (monolithe). En cas de mise à
 * l'échelle horizontale, la remplacer par un stockage partagé (voir PROGRESS_KIFAA.md).
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private record Window(long minute, AtomicInteger count) {
    }

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final int generalLimit;
    private final int authLimit;

    public RateLimitFilter(KifaaProperties props) {
        this.generalLimit = props.security().rateLimitPerMinute();
        this.authLimit = props.security().authRateLimitPerMinute();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Limite stricte : authentification et formulaire public de prospects (anti-abus).
        // Démarrage d'une discussion visiteur : même limite stricte (les messages suivants restent sous la limite générale).
        String uri = request.getRequestURI();
        boolean auth = uri.startsWith("/api/v1/auth/") || uri.startsWith("/api/v1/public/leads")
                || ("POST".equals(request.getMethod()) && "/api/v1/public/support-chat".equals(uri));
        String key = (auth ? "auth:" : "api:") + request.getRemoteAddr();
        long minute = System.currentTimeMillis() / 60_000;
        Window w = windows.compute(key, (k, old) -> old == null || old.minute() != minute
                ? new Window(minute, new AtomicInteger()) : old);
        if (w.count().incrementAndGet() > (auth ? authLimit : generalLimit)) {
            response.setStatus(429);
            response.setContentType("application/json");
            response.getWriter().write("{\"status\":429,\"code\":\"RATE_LIMITED\",\"message\":\"Too many requests\"}");
            return;
        }
        if (windows.size() > 50_000) {
            windows.entrySet().removeIf(e -> e.getValue().minute() != minute);
        }
        chain.doFilter(request, response);
    }
}
