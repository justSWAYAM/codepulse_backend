package com.codepulse_backend.question.dto;

import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import java.util.UUID;

/**
 * Request payload for adding/assigning existing library questions to a subject folder.
 */
public record AssignQuestionsToSubjectRequest(
        @NotEmpty(message = "At least one question must be selected")
        List<UUID> questionIds
) {}

