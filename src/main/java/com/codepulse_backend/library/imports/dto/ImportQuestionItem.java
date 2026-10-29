package com.codepulse_backend.library.imports.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ImportQuestionItem(
        String title,
        String description,
        String difficulty,          // raw text; normalised/validated later (friendlier errors than an enum parse failure)
        Integer points,
        Integer timeLimitMs,        // DSA
        Integer memoryLimitKb,      // DSA
        List<SampleTestCaseImportItem> sampleTestCases, // DSA
        String schemaSql,           // SQL
        Boolean orderMatters,       // SQL
        List<String> options,       // MCQ
        List<Integer> correct,      // MCQ, 1-based option numbers
        String modelAnswer) {       // THEORY

    /**
     * Backward-compatible constructor for callers/tests that do not specify sampleTestCases.
     */
    public ImportQuestionItem(
            String title,
            String description,
            String difficulty,
            Integer points,
            Integer timeLimitMs,
            Integer memoryLimitKb,
            String schemaSql,
            Boolean orderMatters,
            List<String> options,
            List<Integer> correct,
            String modelAnswer) {
        this(title, description, difficulty, points, timeLimitMs, memoryLimitKb, null, schemaSql, orderMatters, options, correct, modelAnswer);
    }
}
