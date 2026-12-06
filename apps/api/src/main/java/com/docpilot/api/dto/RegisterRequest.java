package com.docpilot.api.dto;

import org.jspecify.annotations.Nullable;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank(message = "Email cannot be blank") @Email(message = "Email must be a valid address") @Size(max = 320) String email,
        @NotBlank(message = "Password cannot be blank") @Size(max = 256) String password,
        @Size(max = 100) @Nullable String displayName) {

    @Override
    public String toString() {
        return "RegisterRequest[email=" + email + "]";
    }
}
