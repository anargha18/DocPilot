package com.docpilot.domain;

import java.util.List;

/**
 * Account role. {@code USER} owns documents; {@code ADMIN} additionally operates the platform (DLQ inspection and
 * replay). Admins get no implicit access to other users' documents (ADR-0009).
 */
public enum UserRole {
    USER,
    ADMIN;

    /** Role names granted by this role (an admin is also a user); Spring Security prefixes them with ROLE_. */
    public List<String> grantedRoles() {
        return this == ADMIN ? List.of("USER", "ADMIN") : List.of("USER");
    }
}
