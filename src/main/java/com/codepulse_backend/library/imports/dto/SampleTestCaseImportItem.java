package com.codepulse_backend.library.imports.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SampleTestCaseImportItem(
        String input,
        String expectedOutput
) {}

