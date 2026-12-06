package com.docpilot.api.dto;

import org.jspecify.annotations.Nullable;
import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record UserResponse(UUID id, String email, @Nullable String displayName, UserRole role, List<String> roles,
                           Instant createdAt) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                user.getRole().grantedRoles(), user.getCreatedAt());
    }
}
