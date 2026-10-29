package com.codepulse_backend.session;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CandidateSessionAssignmentResponse(
        UUID candidateId,
        String candidateName,
        String candidateEmail,
        String rollNumber,
        String branch,
        String division,
        String batch,
        UUID sessionId,
        SessionStatus sessionStatus,
        Instant startedAt,
        Instant endsAt,
        Instant submittedAt,
        int faultCount,
        int questionChangeCount,
        BigDecimal questionChangePenalty,
        List<AssignedQuestionSummary> assignedQuestions,
        List<AssignedQuestionSummary> availablePoolQuestions
) {
    public record AssignedQuestionSummary(
            UUID questionId,
            String title,
            int orderIndex,
            int points,
            String difficulty
    ) {}
}

