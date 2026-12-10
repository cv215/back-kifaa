package com.kifaa.identityaccess.security;

import java.util.Set;

/** Principal placé dans le SecurityContext après validation du JWT. */
public record AuthenticatedUser(Long id, String userCode, Long sessionId, Set<String> permissions,
                                Set<String> roles, boolean mustChangePassword) {

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }
}
