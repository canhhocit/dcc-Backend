package com.dcc.auth.security;

public record UserPrincipal(String id, String username, String role) {
    public boolean isAdmin() {
        return "ADMIN".equalsIgnoreCase(role);
    }
}
