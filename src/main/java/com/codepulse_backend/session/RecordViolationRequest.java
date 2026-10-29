package com.codepulse_backend.session;

import jakarta.validation.constraints.NotBlank;

public record RecordViolationRequest(
        @NotBlank(message = "Violation type is required")
        String type
) {}

