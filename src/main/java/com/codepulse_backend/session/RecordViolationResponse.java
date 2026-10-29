package com.codepulse_backend.session;

import java.util.UUID;

public record RecordViolationResponse(
        UUID sessionId,
        int faultCount,
        String violationType
) {}

