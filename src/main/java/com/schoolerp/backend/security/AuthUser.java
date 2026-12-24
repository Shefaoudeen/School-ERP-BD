package com.schoolerp.backend.security;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Signed-in caller, resolved from the bearer token on every request.
 * portal is the part of the application they use ("library"), position what they do there ("librarian").
 */
public record AuthUser(Long id, Long schoolId, String schoolName, String username, String portal, String position, String displayName, String title,
                       String staffId, String studentId, boolean mustChangePassword) {
    /** The one name private records of this person, such as their settings, are kept under. */
    @JsonProperty
    public String key() { return staffId != null ? staffId : studentId != null ? studentId : "account-" + id; }
}
