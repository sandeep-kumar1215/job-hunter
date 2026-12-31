package com.jobhunter.security;

import java.util.Locale;

/**
 * The two kinds of account.
 * ADMIN: the owner; manages sources, users and settings and can see every user's data.
 * VISITOR: signs up himself; sees jobs ranked by his own skills and keeps his own applications and contacts.
 */
public enum UserRole {
    ADMIN, VISITOR;

    /** The name Spring Security uses for this role in URL rules: hasRole("ADMIN") checks "ROLE_ADMIN". */
    public String authority() {
        return "ROLE_" + name();
    }

    /** Reads "admin" / "VISITOR" from a request; a clear message for anything else. */
    public static UserRole parse(String text) {
        if (text != null) {
            for (UserRole role : values()) {
                if (role.name().equals(text.trim().toUpperCase(Locale.ROOT))) return role;
            }
        }
        throw new IllegalArgumentException("Role must be ADMIN or VISITOR");
    }
}
