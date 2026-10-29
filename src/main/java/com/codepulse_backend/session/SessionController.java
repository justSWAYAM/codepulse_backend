package com.codepulse_backend.session;

import com.codepulse_backend.auth.security.CustomUserDetails;
import com.codepulse_backend.common.dto.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/contests/{contestId}/session")
@RequiredArgsConstructor
public class SessionController {

    private final SessionService sessionService;

    @PostMapping("/start")
    @PreAuthorize("hasRole('CANDIDATE')")
    public ResponseEntity<ApiResponse<SessionStartResponse>> startSession(
            @PathVariable UUID contestId
    ) {
        SessionStartResponse response = sessionService.startSession(contestId);

        return ResponseEntity.ok(
                ApiResponse.success(
                        response,
                        "Assessment session started successfully",
                        null
                )
        );
    }

    @GetMapping
    @PreAuthorize("hasRole('CANDIDATE')")
    public ResponseEntity<ApiResponse<SessionResponse>> getSession(
            @PathVariable UUID contestId
    ) {
        SessionResponse response = sessionService.getSession(contestId);

        return ResponseEntity.ok(
                ApiResponse.success(
                        response,
                        "Assessment session retrieved successfully",
                        null
                )
        );
    }

    @PostMapping("/submit")
    @PreAuthorize("hasRole('CANDIDATE')")
    public ResponseEntity<ApiResponse<SessionResponse>> submitSession(
            @PathVariable UUID contestId
    ) {
        SessionResponse response = sessionService.submitSession(contestId);

        return ResponseEntity.ok(
                ApiResponse.success(
                        response,
                        "Assessment session submitted successfully",
                        null
                )
        );
    }

    @PostMapping("/violation")
    @PreAuthorize("hasRole('CANDIDATE')")
    public ResponseEntity<ApiResponse<RecordViolationResponse>> recordViolation(
            @PathVariable UUID contestId,
            @Valid @RequestBody RecordViolationRequest request
    ) {
        RecordViolationResponse response = sessionService.recordViolation(contestId, request.type());

        return ResponseEntity.ok(
                ApiResponse.success(
                        response,
                        "Violation recorded successfully",
                        null
                )
        );
    }

    @GetMapping("/candidate-assignments")
    @PreAuthorize("hasAnyRole('ADMIN', 'EVALUATOR')")
    public ResponseEntity<ApiResponse<List<CandidateSessionAssignmentResponse>>> getCandidateAssignments(
            @PathVariable UUID contestId
    ) {
        List<CandidateSessionAssignmentResponse> response = sessionService.getCandidateAssignments(contestId);

        return ResponseEntity.ok(
                ApiResponse.success(
                        response,
                        "Candidate session assignments retrieved successfully",
                        null
                )
        );
    }

    @PostMapping("/{sessionId}/change-question")
    @PreAuthorize("hasAnyRole('ADMIN', 'EVALUATOR')")
    public ResponseEntity<ApiResponse<CandidateSessionAssignmentResponse>> changeAssignedQuestion(
            @PathVariable UUID contestId,
            @PathVariable UUID sessionId,
            @Valid @RequestBody ChangeSessionQuestionRequest request,
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        CandidateSessionAssignmentResponse response = sessionService.changeAssignedQuestion(
                contestId,
                sessionId,
                request,
                principal.getId()
        );

        return ResponseEntity.ok(
                ApiResponse.success(
                        response,
                        "Assigned question swapped successfully with -5 penalty",
                        null
                )
        );
    }

    @GetMapping(value = "/{sessionId}/live", produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE})
    public SseEmitter subscribeSessionEvents(
            @PathVariable UUID contestId,
            @PathVariable UUID sessionId,
            @AuthenticationPrincipal CustomUserDetails principal
    ) {
        return sessionService.subscribeLiveEvents(contestId, sessionId, principal.getId());
    }
}
