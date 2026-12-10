package com.kifaa.identityaccess.security;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.service.PresenceService;
import com.kifaa.shared.audit.AuditService;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Valide le JWT, vérifie que la session n'est pas révoquée (déconnexion globale effective
 * immédiatement) et bloque toute route tant qu'un changement de mot de passe obligatoire est en attente.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Set<String> ALLOWED_WHEN_PASSWORD_CHANGE_REQUIRED = Set.of(
            "/api/v1/auth/change-password", "/api/v1/auth/logout", "/api/v1/users/me");

    /** Lectures du personnel déjà journalisées récemment (même page) : une ligne toutes les 5 minutes au plus. */
    private static final long READ_LOG_EVERY_MS = 300_000;

    private final JwtService jwtService;
    private final UserSessionRepository sessions;
    private final Clock clock;
    private final PresenceService presence;
    private final AuditService audit;
    private final Map<String, Long> recentReads = new ConcurrentHashMap<>();

    public JwtAuthenticationFilter(JwtService jwtService, UserSessionRepository sessions, Clock clock,
                                   PresenceService presence, AuditService audit) {
        this.jwtService = jwtService;
        this.sessions = sessions;
        this.clock = clock;
        this.presence = presence;
        this.audit = audit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            var parsed = jwtService.parse(header.substring(7));
            if (parsed.isPresent() && sessions.isSessionActive(parsed.get().sessionId(), Instant.now(clock), User.Status.ACTIVE)) {
                AuthenticatedUser user = parsed.get();
                if (user.mustChangePassword()
                        && !ALLOWED_WHEN_PASSWORD_CHANGE_REQUIRED.contains(request.getRequestURI())) {
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    response.setContentType("application/json");
                    response.getWriter().write("{\"status\":403,\"code\":\"PASSWORD_CHANGE_REQUIRED\","
                            + "\"message\":\"You must change your password before continuing\"}");
                    return;
                }
                List<GrantedAuthority> authorities = new ArrayList<>();
                user.permissions().forEach(p -> authorities.add(new SimpleGrantedAuthority(p)));
                user.roles().forEach(r -> authorities.add(new SimpleGrantedAuthority("ROLE_" + r)));
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(user, null, authorities));
                presence.seen(user.id());
                if (isStaff(user)) {
                    try {
                        chain.doFilter(request, response);
                    } finally {
                        logStaffActivity(user, request, response.getStatus());
                    }
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }

    private static boolean isStaff(AuthenticatedUser u) {
        return !u.roles().isEmpty() && !u.roles().contains("USER") && !u.roles().contains("BUSINESS");
    }

    /**
     * Historique détaillé de ce que fait chaque membre du personnel dans la console (consultable par le super administrateur) :
     * toute action (POST, PUT, DELETE) et les pages consultées. Le contenu des messages et les mots de passe ne sont jamais enregistrés.
     */
    private void logStaffActivity(AuthenticatedUser u, HttpServletRequest req, int status) {
        String path = req.getRequestURI();
        boolean read = "GET".equals(req.getMethod());
        if (!path.startsWith("/api/v1/admin") && !path.startsWith("/api/v1/chat")) {
            return;
        }
        if (read && (path.startsWith("/api/v1/chat") || path.equals("/api/v1/admin/dashboard"))) {
            return; // rafraîchissements automatiques
        }
        if (read) {
            String key = u.id() + " " + path;
            long now = System.currentTimeMillis();
            Long prev = recentReads.get(key);
            if (prev != null && now - prev < READ_LOG_EVERY_MS) {
                return;
            }
            recentReads.put(key, now);
            if (recentReads.size() > 20_000) {
                recentReads.clear();
            }
        }
        String q = req.getQueryString();
        String details = req.getMethod() + " " + path + (q == null ? "" : "?" + q) + " -> " + status;
        try {
            audit.logIndependent(u.id(), read ? "STAFF_VIEW" : "STAFF_ACTION", "API", null,
                    details.length() > 500 ? details.substring(0, 500) : details);
        } catch (RuntimeException e) {
            logger.debug("Staff activity not recorded: " + e.getMessage());
        }
    }
}
