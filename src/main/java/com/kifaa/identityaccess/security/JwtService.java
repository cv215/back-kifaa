package com.kifaa.identityaccess.security;

import com.kifaa.shared.config.KifaaProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private static final String ISSUER = "kifaa";
    private final SecretKey key;
    private final int accessMinutes;
    private final Clock clock;

    public JwtService(KifaaProperties props, Clock clock) {
        String secret = props.security().jwtSecret();
        if (secret == null || secret.length() < 64) {
            throw new IllegalStateException("JWT_SECRET must be at least 64 characters (set it in .env)");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.accessMinutes = props.security().accessTokenMinutes();
        this.clock = clock;
    }

    public String issueAccessToken(Long userId, String userCode, Long sessionId, Set<String> permissions,
                                   Set<String> roles, boolean mustChangePassword) {
        Instant now = Instant.now(clock);
        return Jwts.builder()
                .issuer(ISSUER)
                .subject(String.valueOf(userId))
                .claim("code", userCode)
                .claim("sid", sessionId)
                .claim("perms", List.copyOf(permissions))
                .claim("roles", List.copyOf(roles))
                .claim("mcp", mustChangePassword)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(accessMinutes * 60L)))
                .signWith(key)
                .compact();
    }

    public int accessTokenSeconds() {
        return accessMinutes * 60;
    }

    public Optional<AuthenticatedUser> parse(String token) {
        try {
            Claims c = Jwts.parser().verifyWith(key).requireIssuer(ISSUER).clock(() -> Date.from(Instant.now(clock)))
                    .build().parseSignedClaims(token).getPayload();
            return Optional.of(new AuthenticatedUser(
                    Long.valueOf(c.getSubject()),
                    c.get("code", String.class),
                    c.get("sid", Number.class).longValue(),
                    toSet(c.get("perms", List.class)),
                    toSet(c.get("roles", List.class)),
                    Boolean.TRUE.equals(c.get("mcp", Boolean.class))));
        } catch (JwtException | IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }

    private static Set<String> toSet(List<?> list) {
        Set<String> s = new HashSet<>();
        if (list != null) {
            list.forEach(o -> s.add(String.valueOf(o)));
        }
        return s;
    }
}
