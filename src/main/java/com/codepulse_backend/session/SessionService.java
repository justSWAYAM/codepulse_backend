package com.codepulse_backend.session;

import com.codepulse_backend.auth.security.CustomUserDetails;
import com.codepulse_backend.common.audit.AuditService;
import com.codepulse_backend.common.enums.ContestCandidateStatus;
import com.codepulse_backend.common.enums.ContestStatus;
import com.codepulse_backend.common.enums.Role;
import com.codepulse_backend.common.exception.AccessDeniedException;
import com.codepulse_backend.common.exception.BadRequestException;
import com.codepulse_backend.common.exception.InvalidStateException;
import com.codepulse_backend.common.exception.ResourceNotFoundException;
import com.codepulse_backend.common.exception.UnauthorizedException;
import com.codepulse_backend.contest.entity.Contest;
import com.codepulse_backend.contest.entity.ContestCandidate;
import com.codepulse_backend.contest.repository.ContestCandidateRepository;
import com.codepulse_backend.contest.repository.ContestRepository;
import com.codepulse_backend.question.entity.Question;
import com.codepulse_backend.question.repository.QuestionRepository;
import com.codepulse_backend.session.event.SessionEventService;
import com.codepulse_backend.submission.entity.Submission;
import com.codepulse_backend.submission.repository.SubmissionRepository;
import com.codepulse_backend.user.User;
import com.codepulse_backend.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SessionService {

    private final AssessmentSessionRepository sessionRepository;
    private final ContestRepository contestRepository;
    private final ContestCandidateRepository contestCandidateRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final QuestionRepository questionRepository;
    private final SessionAssignedQuestionRepository sessionAssignedQuestionRepository;
    private final SessionQuestionChangeRepository sessionQuestionChangeRepository;
    private final SubmissionRepository submissionRepository;
    private final SessionEventService sessionEventService;

    /*
     * noRollbackFor: the expired-resume branch finalizes the session and then throws.
     * Without this the exception would roll the finalization back. (Calling the
     * REQUIRES_NEW autoSubmitExpiredSession() from here doesn't help — it's a
     * self-invocation, so Spring's proxy never applies the new transaction.)
     */
    @Transactional(noRollbackFor = InvalidStateException.class)
    public SessionStartResponse startSession(UUID contestId) {
        User candidate = getCurrentUser();

        Contest contest = contestRepository.findById(contestId)
                .orElseThrow(() -> new ResourceNotFoundException("Contest not found with id: " + contestId));

        ContestCandidate assignment = contestCandidateRepository
                .findByContestIdAndCandidateIdForUpdate(contestId, candidate.getId())
                .orElseThrow(() -> new AccessDeniedException(
                        "You are not assigned to this contest"
                ));

        if (contest.getStatus() != ContestStatus.ONGOING) {
            throw new InvalidStateException("The contest is not currently ongoing");
        }

        Instant now = Instant.now(clock);

        var existingSession = sessionRepository
                .findByContestIdAndCandidateIdForUpdate(contestId, candidate.getId());

        if (existingSession.isPresent()) {
            AssessmentSession session = existingSession.get();

            if (session.getStatus() == SessionStatus.IN_PROGRESS) {
                if (!now.isBefore(session.getEndsAt())) {
                    finalizeSession(session, SessionStatus.AUTO_SUBMITTED, now);
                    throw new InvalidStateException("Your assessment time has expired");
                }

                return toStartResponse(session, true);
            }

            throw new InvalidStateException("You have already completed this assessment");
        }

        Instant endsAt = now.plusSeconds(contest.getDurationMinutes() * 60L);

        if (contest.getEndTime().isBefore(endsAt)) {
            endsAt = contest.getEndTime();
        }

        if (!endsAt.isAfter(now)) {
            throw new InvalidStateException("The contest has already ended");
        }

        AssessmentSession session = new AssessmentSession();
        session.setContestId(contestId);
        session.setCandidateId(candidate.getId());
        session.setStartedAt(now);
        session.setEndsAt(endsAt);
        session.setStatus(SessionStatus.IN_PROGRESS);

        AssessmentSession savedSession = sessionRepository.save(session);

        if (contest.isRandomizeQuestions()) {
            List<Question> pool = new ArrayList<>(questionRepository.findAllByContestIdOrderByOrderIndex(contestId));
            int count = contest.getQuestionsPerCandidate() != null ? contest.getQuestionsPerCandidate() : pool.size();
            if (pool.size() < count) {
                throw new InvalidStateException("Contest question pool is smaller than required questions per candidate");
            }
            Collections.shuffle(pool);
            List<SessionAssignedQuestion> assigned = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                assigned.add(SessionAssignedQuestion.builder()
                        .sessionId(savedSession.getId())
                        .questionId(pool.get(i).getId())
                        .assignedOrder(i + 1)
                        .build());
            }
            sessionAssignedQuestionRepository.saveAll(assigned);
        }

        assignment.setStatus(ContestCandidateStatus.IN_PROGRESS);
        contestCandidateRepository.save(assignment);

        auditService.log(
                candidate.getId(),
                SessionAuditAction.SESSION_STARTED,
                "ASSESSMENT_SESSION",
                savedSession.getId(),
                "Candidate started an assessment session"
        );

        eventPublisher.publishEvent(new SessionStartedEvent(
                savedSession.getId(),
                contestId,
                candidate.getId()
        ));

        return toStartResponse(savedSession, false);
    }

    @Transactional
    public SessionResponse getSession(UUID contestId) {
        User candidate = getCurrentUser();

        Instant now = Instant.now(clock);

        // Locked read: this may finalize the session, and must not race the
        // auto-submit scheduler or an explicit submit (double finalize / event)
        Optional<AssessmentSession> optionalSession =
                sessionRepository.findByContestIdAndCandidateIdForUpdate(
                        contestId,
                        candidate.getId()
                );

        if (optionalSession.isEmpty()) {
            return new SessionResponse(
                    null,                         // sessionId
                    contestId,                    // contestId
                    SessionStatus.NOT_YET_STARTED,
                    null,                         // startedAt
                    null,                         // endsAt
                    null,                         // submittedAt
                    now,                          // serverTime
                    0,                            // remainingSeconds
                    0                             // faultCount
            );
        }

        AssessmentSession session = optionalSession.get();

        if (session.getStatus() == SessionStatus.IN_PROGRESS
                && !now.isBefore(session.getEndsAt())) {
            finalizeSession(session, SessionStatus.AUTO_SUBMITTED, now);
        }

        return toResponse(session);
    }

    @Transactional
    public SessionResponse submitSession(UUID contestId) {
        User candidate = getCurrentUser();

        // Scoped to the current candidate, so this is also the ownership check
        AssessmentSession session = sessionRepository
                .findByContestIdAndCandidateIdForUpdate(contestId, candidate.getId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Assessment session not found"
                ));

        if (session.getStatus() != SessionStatus.IN_PROGRESS) {
            return toResponse(session);
        }

        Instant now = Instant.now(clock);

        if (!now.isBefore(session.getEndsAt())) {
            finalizeSession(session, SessionStatus.AUTO_SUBMITTED, now);
        } else {
            finalizeSession(session, SessionStatus.SUBMITTED, now);
        }

        return toResponse(session);
    }

    /**
     * Called by the scheduler and when a candidate attempts to resume an
     * already-expired session. Uses its own transaction so finalization
     * persists independently of the caller's transaction.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void autoSubmitExpiredSession(UUID sessionId) {
        AssessmentSession session = sessionRepository.findByIdForUpdate(sessionId)
                .orElse(null);

        if (session == null || session.getStatus() != SessionStatus.IN_PROGRESS) {
            return;
        }

        Instant now = Instant.now(clock);

        if (now.isBefore(session.getEndsAt())) {
            return;
        }

        finalizeSession(session, SessionStatus.AUTO_SUBMITTED, now);
    }

    private void finalizeSession(
            AssessmentSession session,
            SessionStatus finalStatus,
            Instant now
    ) {
        if (session.getStatus() != SessionStatus.IN_PROGRESS) {
            return;
        }

        session.setStatus(finalStatus);
        session.setSubmittedAt(
                now.isAfter(session.getEndsAt()) ? session.getEndsAt() : now
        );
        sessionRepository.save(session);

        contestCandidateRepository
                .findByContestIdAndCandidateId(
                        session.getContestId(),
                        session.getCandidateId()
                )
                .ifPresent(assignment -> {
                    assignment.setStatus(ContestCandidateStatus.COMPLETED);
                    contestCandidateRepository.save(assignment);
                });

        String auditAction = finalStatus == SessionStatus.SUBMITTED
                ? SessionAuditAction.SESSION_SUBMITTED
                : SessionAuditAction.SESSION_AUTO_SUBMITTED;

        auditService.log(
                session.getCandidateId(),
                auditAction,
                "ASSESSMENT_SESSION",
                session.getId(),
                "Assessment session finalized with status " + finalStatus
        );

        eventPublisher.publishEvent(new SessionFinalizedEvent(
                session.getId(),
                session.getContestId(),
                session.getCandidateId(),
                finalStatus
        ));
    }

    @Transactional
    public RecordViolationResponse recordViolation(UUID contestId, String violationType) {
        User candidate = getCurrentUser();
        AssessmentSession session = sessionRepository.findByContestIdAndCandidateId(contestId, candidate.getId())
                .orElseThrow(() -> new AccessDeniedException("No active assessment session"));

        if (session.getStatus() != SessionStatus.IN_PROGRESS) {
            throw new InvalidStateException("Assessment session is not in progress");
        }

        session.setFaultCount(session.getFaultCount() + 1);

        String entry = String.format("{\"type\":\"%s\",\"timestamp\":\"%s\"}",
                violationType == null ? "UNKNOWN" : violationType.replace("\"", ""),
                Instant.now(clock).toString());

        if (session.getViolationLog() == null || session.getViolationLog().isBlank()) {
            session.setViolationLog("[" + entry + "]");
        } else {
            String current = session.getViolationLog().trim();
            if (current.endsWith("]")) {
                session.setViolationLog(current.substring(0, current.length() - 1) + "," + entry + "]");
            } else {
                session.setViolationLog("[" + entry + "]");
            }
        }

        sessionRepository.save(session);

        return new RecordViolationResponse(session.getId(), session.getFaultCount(), violationType);
    }

    // ─── Live Monitoring & Question Change ─────────────────────────────────────

    @Transactional(readOnly = true)
    public List<CandidateSessionAssignmentResponse> getCandidateAssignments(UUID contestId) {
        Contest contest = contestRepository.findById(contestId)
                .orElseThrow(() -> new ResourceNotFoundException("Contest not found with id: " + contestId));

        List<ContestCandidate> candidates = contestCandidateRepository.findAllByContestId(contestId);
        List<Question> contestQuestions = questionRepository.findAllByContestIdOrderByOrderIndex(contestId);
        Map<UUID, Question> questionMap = contestQuestions.stream()
                .collect(Collectors.toMap(Question::getId, Function.identity()));

        List<AssessmentSession> sessions = sessionRepository.findAllByContestId(contestId);
        Map<UUID, AssessmentSession> sessionByCandidateId = sessions.stream()
                .collect(Collectors.toMap(AssessmentSession::getCandidateId, Function.identity(), (a, b) -> a));

        List<CandidateSessionAssignmentResponse> response = new ArrayList<>();

        for (ContestCandidate cc : candidates) {
            User user = cc.getCandidate();
            AssessmentSession session = sessionByCandidateId.get(user.getId());

            List<CandidateSessionAssignmentResponse.AssignedQuestionSummary> assignedSummaries = new ArrayList<>();
            List<CandidateSessionAssignmentResponse.AssignedQuestionSummary> availablePool = new ArrayList<>();

            if (session != null) {
                List<SessionAssignedQuestion> saqs = sessionAssignedQuestionRepository
                        .findAllBySessionIdOrderByAssignedOrderAsc(session.getId());
                Set<UUID> assignedIds = saqs.stream().map(SessionAssignedQuestion::getQuestionId).collect(Collectors.toSet());

                for (SessionAssignedQuestion saq : saqs) {
                    Question q = questionMap.get(saq.getQuestionId());
                    if (q != null) {
                        assignedSummaries.add(new CandidateSessionAssignmentResponse.AssignedQuestionSummary(
                                q.getId(),
                                q.getTitle(),
                                saq.getAssignedOrder(),
                                q.getPoints(),
                                q.getDifficulty() != null ? q.getDifficulty().name() : "MEDIUM"
                        ));
                    }
                }

                if (contest.isRandomizeQuestions()) {
                    for (Question q : contestQuestions) {
                        if (!assignedIds.contains(q.getId())) {
                            availablePool.add(new CandidateSessionAssignmentResponse.AssignedQuestionSummary(
                                    q.getId(),
                                    q.getTitle(),
                                    q.getOrderIndex(),
                                    q.getPoints(),
                                    q.getDifficulty() != null ? q.getDifficulty().name() : "MEDIUM"
                            ));
                        }
                    }
                }
            } else if (contest.isRandomizeQuestions()) {
                for (Question q : contestQuestions) {
                    availablePool.add(new CandidateSessionAssignmentResponse.AssignedQuestionSummary(
                            q.getId(),
                            q.getTitle(),
                            q.getOrderIndex(),
                            q.getPoints(),
                            q.getDifficulty() != null ? q.getDifficulty().name() : "MEDIUM"
                    ));
                }
            }

            response.add(new CandidateSessionAssignmentResponse(
                    user.getId(),
                    user.getFullName(),
                    user.getEmail(),
                    user.getRollNumber(),
                    user.getBranch(),
                    user.getDivision(),
                    user.getBatch(),
                    session != null ? session.getId() : null,
                    session != null ? session.getStatus() : SessionStatus.NOT_YET_STARTED,
                    session != null ? session.getStartedAt() : null,
                    session != null ? session.getEndsAt() : null,
                    session != null ? session.getSubmittedAt() : null,
                    session != null ? session.getFaultCount() : 0,
                    session != null ? session.getQuestionChangeCount() : 0,
                    session != null ? session.getQuestionChangePenalty() : BigDecimal.ZERO,
                    assignedSummaries,
                    availablePool
            ));
        }

        return response;
    }

    @Transactional
    public CandidateSessionAssignmentResponse changeAssignedQuestion(
            UUID contestId,
            UUID sessionId,
            ChangeSessionQuestionRequest request,
            UUID actorId
    ) {
        Contest contest = contestRepository.findById(contestId)
                .orElseThrow(() -> new ResourceNotFoundException("Contest not found with id: " + contestId));

        if (contest.getStatus() != ContestStatus.ONGOING) {
            throw new InvalidStateException("Assigned questions can only be changed while the contest is live");
        }

        if (!contest.isRandomizeQuestions()) {
            throw new InvalidStateException("Question swapping is only supported for contests with random question assignment");
        }

        AssessmentSession session = sessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Session not found with id: " + sessionId));

        if (!session.getContestId().equals(contestId)) {
            throw new BadRequestException("Session does not belong to this contest");
        }

        if (session.getStatus() != SessionStatus.IN_PROGRESS) {
            throw new InvalidStateException("Cannot change questions for a session that is " + session.getStatus());
        }

        Instant now = Instant.now(clock);
        if (!now.isBefore(session.getEndsAt())) {
            finalizeSession(session, SessionStatus.AUTO_SUBMITTED, now);
            throw new InvalidStateException("Assessment session has expired");
        }

        List<SessionAssignedQuestion> assignedList = sessionAssignedQuestionRepository
                .findAllBySessionIdOrderByAssignedOrderAsc(sessionId);

        SessionAssignedQuestion currentSaq = assignedList.stream()
                .filter(saq -> saq.getQuestionId().equals(request.currentQuestionId()))
                .findFirst()
                .orElseThrow(() -> new BadRequestException("The specified current question is not assigned to this session"));

        Question newQuestion = questionRepository.findById(request.newQuestionId())
                .orElseThrow(() -> new ResourceNotFoundException("Replacement question not found"));

        if (!newQuestion.getContestId().equals(contestId)) {
            throw new BadRequestException("Replacement question does not belong to this contest");
        }

        boolean alreadyAssigned = assignedList.stream()
                .anyMatch(saq -> saq.getQuestionId().equals(request.newQuestionId()));
        if (alreadyAssigned) {
            throw new BadRequestException("Replacement question is already assigned to this candidate");
        }

        // 1. Swap question in session_assigned_questions, maintaining assignedOrder
        currentSaq.setQuestionId(request.newQuestionId());
        sessionAssignedQuestionRepository.save(currentSaq);

        // 2. Mark any existing submissions on the old question as question_changed = true
        List<Submission> oldSubmissions = submissionRepository.findAllBySessionIdAndQuestionId(sessionId, request.currentQuestionId());
        for (Submission s : oldSubmissions) {
            s.setQuestionChanged(true);
        }
        if (!oldSubmissions.isEmpty()) {
            submissionRepository.saveAll(oldSubmissions);
        }

        // 3. Apply penalty: +1 count, +5.00 score deduction
        BigDecimal penaltyApplied = new BigDecimal("5.00");
        session.setQuestionChangeCount(session.getQuestionChangeCount() + 1);
        session.setQuestionChangePenalty(
                (session.getQuestionChangePenalty() != null ? session.getQuestionChangePenalty() : BigDecimal.ZERO)
                        .add(penaltyApplied)
        );
        sessionRepository.save(session);

        // 4. Save audit record
        SessionQuestionChange changeRecord = SessionQuestionChange.builder()
                .sessionId(sessionId)
                .oldQuestionId(request.currentQuestionId())
                .newQuestionId(request.newQuestionId())
                .changedBy(actorId)
                .penaltyApplied(penaltyApplied)
                .reason(request.reason())
                .build();
        sessionQuestionChangeRepository.save(changeRecord);

        // 5. System audit log
        auditService.log(
                actorId,
                SessionAuditAction.QUESTION_CHANGED,
                "ASSESSMENT_SESSION",
                sessionId,
                String.format("Swapped question %s to %s (-5.00 pts penalty applied). Reason: %s",
                        request.currentQuestionId(), request.newQuestionId(), request.reason() != null ? request.reason() : "N/A")
        );

        // 6. Push real-time SSE notification to candidate session
        sessionEventService.publishQuestionChanged(sessionId, request.currentQuestionId(), request.newQuestionId());

        return buildCandidateAssignment(contest, session);
    }

    private CandidateSessionAssignmentResponse buildCandidateAssignment(Contest contest, AssessmentSession session) {
        User user = userRepository.findById(session.getCandidateId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        List<Question> contestQuestions = questionRepository.findAllByContestIdOrderByOrderIndex(contest.getId());
        Map<UUID, Question> questionMap = contestQuestions.stream()
                .collect(Collectors.toMap(Question::getId, Function.identity()));

        List<SessionAssignedQuestion> saqs = sessionAssignedQuestionRepository
                .findAllBySessionIdOrderByAssignedOrderAsc(session.getId());
        Set<UUID> assignedIds = saqs.stream().map(SessionAssignedQuestion::getQuestionId).collect(Collectors.toSet());

        List<CandidateSessionAssignmentResponse.AssignedQuestionSummary> assignedSummaries = new ArrayList<>();
        List<CandidateSessionAssignmentResponse.AssignedQuestionSummary> availablePool = new ArrayList<>();

        for (SessionAssignedQuestion saq : saqs) {
            Question q = questionMap.get(saq.getQuestionId());
            if (q != null) {
                assignedSummaries.add(new CandidateSessionAssignmentResponse.AssignedQuestionSummary(
                        q.getId(),
                        q.getTitle(),
                        saq.getAssignedOrder(),
                        q.getPoints(),
                        q.getDifficulty() != null ? q.getDifficulty().name() : "MEDIUM"
                ));
            }
        }

        for (Question q : contestQuestions) {
            if (!assignedIds.contains(q.getId())) {
                availablePool.add(new CandidateSessionAssignmentResponse.AssignedQuestionSummary(
                        q.getId(),
                        q.getTitle(),
                        q.getOrderIndex(),
                        q.getPoints(),
                        q.getDifficulty() != null ? q.getDifficulty().name() : "MEDIUM"
                ));
            }
        }

        return new CandidateSessionAssignmentResponse(
                user.getId(),
                user.getFullName(),
                user.getEmail(),
                user.getRollNumber(),
                user.getBranch(),
                user.getDivision(),
                user.getBatch(),
                session.getId(),
                session.getStatus(),
                session.getStartedAt(),
                session.getEndsAt(),
                session.getSubmittedAt(),
                session.getFaultCount(),
                session.getQuestionChangeCount(),
                session.getQuestionChangePenalty(),
                assignedSummaries,
                availablePool
        );
    }

    private User getCurrentUser() {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null || !authentication.isAuthenticated()) {
            throw new UnauthorizedException("User is not authenticated");
        }

        Object principal = authentication.getPrincipal();

        if (principal instanceof CustomUserDetails userDetails) {
            return userRepository.findById(userDetails.getId())
                    .orElseThrow(() -> new UnauthorizedException("Authenticated user not found"));
        }

        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new UnauthorizedException("Authenticated user not found"));
    }

    private SessionStartResponse toStartResponse(
            AssessmentSession session,
            boolean resumed
    ) {
        Instant serverTime = clock.instant();

        long remainingSeconds =
                session.getStatus() == SessionStatus.IN_PROGRESS
                        ? Math.max(
                        0,
                        Duration.between(serverTime, session.getEndsAt()).getSeconds()
                )
                        : 0;

        return new SessionStartResponse(
                session.getId(),
                session.getContestId(),
                session.getStatus(),
                session.getStartedAt(),
                session.getEndsAt(),
                serverTime,
                remainingSeconds,
                resumed,
                session.getFaultCount()
        );
    }

    private SessionResponse toResponse(AssessmentSession session) {
        Instant serverTime = clock.instant();

        long remainingSeconds =
                session.getStatus() == SessionStatus.IN_PROGRESS
                        ? Math.max(
                        0,
                        Duration.between(serverTime, session.getEndsAt()).getSeconds()
                )
                        : 0;

        return new SessionResponse(
                session.getId(),
                session.getContestId(),
                session.getStatus(),
                session.getStartedAt(),
                session.getEndsAt(),
                session.getSubmittedAt(),
                serverTime,
                remainingSeconds,
                session.getFaultCount()
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeSessionOnContestCompletion(UUID sessionId) {
        AssessmentSession session = sessionRepository.findByIdForUpdate(sessionId)
                .orElse(null);

        if (session == null || session.getStatus() != SessionStatus.IN_PROGRESS) {
            return;
        }

        finalizeSession(
                session,
                SessionStatus.AUTO_SUBMITTED,
                Instant.now(clock)
        );
    }

    @Transactional(readOnly = true)
    public AssessmentSession requireActiveSession(UUID contestId, UUID candidateId) {
        AssessmentSession session = sessionRepository.findByContestIdAndCandidateId(contestId, candidateId)
                .orElseThrow(() -> new AccessDeniedException("No active assessment session"));

        if (session.getStatus() != SessionStatus.IN_PROGRESS) {
            throw new InvalidStateException("Assessment session is not in progress");
        }

        if (!Instant.now(clock).isBefore(session.getEndsAt())) {
            throw new InvalidStateException("Assessment session has expired");
        }

        return session;
    }

    public SseEmitter subscribeLiveEvents(UUID contestId, UUID sessionId, UUID actorId) {
        AssessmentSession session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Session not found with id: " + sessionId));

        if (!session.getContestId().equals(contestId)) {
            throw new BadRequestException("Session does not belong to this contest");
        }

        User user = userRepository.findById(actorId)
                .orElseThrow(() -> new UnauthorizedException("Authenticated user not found"));

        boolean isStaff = user.getRole() == Role.ADMIN || user.getRole() == Role.EVALUATOR;
        if (!isStaff && !session.getCandidateId().equals(actorId)) {
            throw new AccessDeniedException("You are not allowed to listen to events for this session");
        }

        return sessionEventService.subscribe(sessionId, actorId);
    }
}
