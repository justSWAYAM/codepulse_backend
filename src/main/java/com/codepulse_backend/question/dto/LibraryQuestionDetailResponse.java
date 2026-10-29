package com.codepulse_backend.question.dto;

import com.codepulse_backend.common.enums.Difficulty;
import com.codepulse_backend.common.enums.QuestionType;
import com.codepulse_backend.testcase.dto.TestCaseAdminResponse;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record LibraryQuestionDetailResponse(
        UUID id,
        String title,
        String description,
        QuestionType questionType,
        Difficulty difficulty,
        int points,
        int timeLimitMs,
        int memoryLimitKb,
        UUID subjectId,
        String subjectName,
        String authorName,
        UUID createdBy,
        Instant createdAt,
        List<TestCaseAdminResponse> testCases,
        List<McqOptionAdminResponse> options,
        String schemaSql,
        Boolean orderMatters,
        String modelAnswer
) {}

