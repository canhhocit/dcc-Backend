package com.dcc.auth.security;

import com.dcc.common.exception.DccException;
import org.springframework.http.HttpStatus;

public final class AuthContext {

    private static final ThreadLocal<UserPrincipal> CURRENT = new ThreadLocal<>();

    private AuthContext() {
    }

    public static void set(UserPrincipal principal) {
        if (principal == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(principal);
        }
    }

    public static UserPrincipal current() {
        return CURRENT.get();
    }

    public static String currentUserId() {
        UserPrincipal p = CURRENT.get();
        return p == null ? null : p.id();
    }

    public static String requireUserId() {
        UserPrincipal p = CURRENT.get();
        if (p == null) {
            throw new DccException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        return p.id();
    }

    public static boolean isAdmin() {
        UserPrincipal p = CURRENT.get();
        // When AuthFilter is disabled (e.g. unit tests without auth), treat as admin/local
        return p == null || p.isAdmin();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
