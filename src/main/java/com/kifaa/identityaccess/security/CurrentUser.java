package com.kifaa.identityaccess.security;

import com.kifaa.shared.error.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class CurrentUser {

    private CurrentUser() {
    }

    public static AuthenticatedUser get() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a != null && a.getPrincipal() instanceof AuthenticatedUser u) {
            return u;
        }
        throw new BusinessException("UNAUTHENTICATED", HttpStatus.UNAUTHORIZED, "Authentication required");
    }

    public static Long id() {
        return get().id();
    }
}
