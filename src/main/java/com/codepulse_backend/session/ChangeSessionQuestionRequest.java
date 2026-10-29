package com.codepulse_backend.session;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record ChangeSessionQuestionRequest(
        @NotNull(message = "Current question ID is required")
        UUID currentQuestionId,

        @NotNull(message = "New question ID is required")
        UUID newQuestionId,

        String reason
) {}

