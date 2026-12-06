package com.docpilot.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank(message = "Email cannot be blank") @Size(max = 320) String email,
        @NotBlank(message = "Password cannot be blank") @Size(max = 256) String password) {

    @Override
    public String toString() {
        return "LoginRequest[email=" + email + "]";
    }
}
