package com.codepulse_backend.contest.service;

import com.codepulse_backend.common.audit.AuditService;
import com.codepulse_backend.common.dto.PagedResponse;
import com.codepulse_backend.common.enums.ContestStatus;
import com.codepulse_backend.common.enums.Role;
import com.codepulse_backend.common.exception.AccessDeniedException;
import com.codepulse_backend.common.exception.InvalidStateException;
import com.codepulse_backend.common.exception.ResourceNotFoundException;
import com.codepulse_backend.contest.dto.*;
import com.codepulse_backend.contest.entity.Contest;
import com.codepulse_backend.contest.entity.ContestCandidate;
import com.codepulse_backend.contest.repository.ContestCandidateRepository;
import com.codepulse_backend.contest.repository.ContestRepository;
import com.codepulse_backend.question.entity.McqOption;
import com.codepulse_backend.question.entity.Question;
import com.codepulse_backend.question.repository.McqOptionRepository;
import com.codepulse_backend.question.repository.QuestionRepository;
import com.codepulse_backend.session.AssessmentSessionRepository;
import com.codepulse_backend.testcase.entity.TestCase;
import com.codepulse_backend.testcase.repository.TestCaseRepository;
import com.codepulse_backend.user.User;
import com.codepulse_backend.user.dto.UserSummaryResponse;
import com.codepulse_backend.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class ContestService {

    private final ContestRepository contestRepository;
    private final ContestCandidateRepository contestCandidateRepository;
    private final UserRepository userRepository;
    private final AssessmentSessionRepository assessmentSessionRepository;
    private final QuestionRepository questionRepository;
    private final TestCaseRepository testCaseRepository;
    private final McqOptionRepository mcqOptionRepository;
    private final JdbcTemplate jdbcTemplate;
    private final AuditService auditService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

    // ─── Create ───────────────────────────────────────────────────────────────

    @Transactional
    public ContestResponse createContest(CreateContestRequest request) {
        User currentUser = getCurrentAuthenticatedUser();

        if (!request.endTime().isAfter(request.startTime())) {
            throw new InvalidStateException("End time must be after start time");
        }

        Contest contest = Contest.builder()
                .title(request.title())
                .description(request.description())
                .startTime(request.startTime())
                .endTime(request.endTime())
                .durationMinutes(request.durationMinutes())
                .allowedLanguages(request.allowedLanguages())
                .status(ContestStatus.DRAFT)
                .randomizeQuestions(request.randomizeQuestions() != null && request.randomizeQuestions())
                .questionsPerCandidate(request.questionsPerCandidate())
                .build();

        Contest saved = contestRepository.save(contest);
        auditService.log(currentUser.getId(), "CONTEST_CREATED", "CONTEST", saved.getId(),
                "Admin created contest: " + saved.getTitle());

        return toContestResponse(saved);
    }

    // ─── Update ───────────────────────────────────────────────────────────────

    @Transactional
    public ContestResponse updateContest(UUID id, UpdateContestRequest request) {
        Contest contest = findContestById(id);

        if (contest.getStatus() != ContestStatus.DRAFT) {
            throw new InvalidStateException("Only DRAFT contests can be updated. Current status: " + contest.getStatus());
        }

        if (request.title() != null && request.title().isBlank()) {
            throw new InvalidStateException("Title must not be blank");
        }

        if (request.title() != null)            contest.setTitle(request.title().trim());
        if (request.description() != null)      contest.setDescription(request.description());
        if (request.startTime() != null)        contest.setStartTime(request.startTime());
        if (request.endTime() != null)          contest.setEndTime(request.endTime());
        if (request.durationMinutes() != null)  contest.setDurationMinutes(request.durationMinutes());
        if (request.allowedLanguages() != null) contest.setAllowedLanguages(request.allowedLanguages());
        if (request.randomizeQuestions() != null) contest.setRandomizeQuestions(request.randomizeQuestions());
        if (request.questionsPerCandidate() != null) contest.setQuestionsPerCandidate(request.questionsPerCandidate());

        if (contest.isRandomizeQuestions()) {
            if (contest.getQuestionsPerCandidate() == null || contest.getQuestionsPerCandidate() < 1) {
                throw new InvalidStateException("When random question assignment is enabled, questionsPerCandidate must be at least 1");
            }
            long questionCount = questionRepository.countByContestId(id);
            if (questionCount > 0 && contest.getQuestionsPerCandidate() > questionCount) {
                throw new InvalidStateException("Questions per candidate (" + contest.getQuestionsPerCandidate()
                        + ") cannot exceed total question pool (" + questionCount + ")");
            }
        }

        // Re-validate time range if either was changed
        if (!contest.getEndTime().isAfter(contest.getStartTime())) {
            throw new InvalidStateException("End time must be after start time");
        }
        if ((request.startTime() != null || request.endTime() != null)
                && !contest.getStartTime().isAfter(Instant.now())) {
            throw new InvalidStateException("Start time must be in the future");
        }

        return toContestResponse(contestRepository.save(contest));
    }

    // ─── Delete ───────────────────────────────────────────────────────────────

    /**
     * Contests cannot be deleted while ONGOING (live). When deleting non-live contests
     * (DRAFT, PUBLISHED, or COMPLETED), all dependent session, submission, and result records
     * are cleanly purged in foreign-key order.
     */
    @Transactional
    public void deleteContest(UUID id) {
        Contest contest = findContestById(id);
        User currentUser = getCurrentAuthenticatedUser();

        if (contest.getStatus() == ContestStatus.ONGOING) {
            throw new InvalidStateException("Cannot delete a contest while it is live. Wait for it to complete or end it first.");
        }

        // Clean up dependent records in foreign-key order
        jdbcTemplate.update("DELETE FROM result_question_scores WHERE result_id IN (SELECT id FROM results WHERE contest_id = ?)", id);
        jdbcTemplate.update("DELETE FROM manual_evaluations WHERE session_id IN (SELECT id FROM assessment_sessions WHERE contest_id = ?)", id);
        jdbcTemplate.update("DELETE FROM results WHERE contest_id = ?", id);
        jdbcTemplate.update("DELETE FROM submission_test_case_results WHERE submission_id IN (SELECT s.id FROM submissions s JOIN assessment_sessions a ON a.id = s.session_id WHERE a.contest_id = ?)", id);
        jdbcTemplate.update("DELETE FROM submissions WHERE session_id IN (SELECT id FROM assessment_sessions WHERE contest_id = ?)", id);
        jdbcTemplate.update("DELETE FROM assessment_sessions WHERE contest_id = ?", id);
        jdbcTemplate.update("DELETE FROM mcq_options WHERE question_id IN (SELECT id FROM questions WHERE contest_id = ?)", id);
        jdbcTemplate.update("DELETE FROM test_cases WHERE question_id IN (SELECT id FROM questions WHERE contest_id = ?)", id);
        jdbcTemplate.update("DELETE FROM questions WHERE contest_id = ?", id);
        jdbcTemplate.update("DELETE FROM contest_candidates WHERE contest_id = ?", id);

        contestRepository.delete(contest);
        auditService.log(currentUser.getId(), "CONTEST_DELETED", "CONTEST", id,
                "Admin deleted contest: " + contest.getTitle());
        log.info("Contest {} ({}) deleted by {}", id, contest.getTitle(), currentUser.getEmail());
    }

    // ─── Publish ──────────────────────────────────────────────────────────────

    @Transactional
    public ContestResponse publishContest(UUID id) {
        User currentUser = getCurrentAuthenticatedUser();
        Contest contest = findContestById(id);

        if (contest.getStatus() != ContestStatus.DRAFT) {
            throw new InvalidStateException("Only DRAFT contests can be published. Current status: " + contest.getStatus());
        }

        long candidateCount = contestCandidateRepository.countByContestId(id);
        if (candidateCount == 0) {
            throw new InvalidStateException("Cannot publish a contest with no candidates assigned");
        }

        if (!contest.getStartTime().isAfter(Instant.now())) {
            throw new InvalidStateException("Cannot publish a contest whose start time has passed. Update the schedule first.");
        }

        if (contest.isRandomizeQuestions()) {
            if (contest.getQuestionsPerCandidate() == null || contest.getQuestionsPerCandidate() < 1) {
                throw new InvalidStateException("Cannot publish contest: questionsPerCandidate must be at least 1 when random question assignment is enabled");
            }
            long questionCount = questionRepository.countByContestId(id);
            if (questionCount < contest.getQuestionsPerCandidate()) {
                throw new InvalidStateException("Cannot publish contest: questionsPerCandidate (" + contest.getQuestionsPerCandidate()
                        + ") exceeds available questions (" + questionCount + ")");
            }
        }

        contest.setStatus(ContestStatus.PUBLISHED);
        Contest saved = contestRepository.save(contest);

        auditService.log(currentUser.getId(), "CONTEST_PUBLISHED", "CONTEST", saved.getId(),
                "Admin published contest: " + saved.getTitle());
        log.info("Contest {} published by {}", id, currentUser.getEmail());

        return toContestResponse(saved);
    }

    // ─── List ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PagedResponse<ContestResponse> getContests(ContestStatus statusFilter, Pageable pageable) {
        User currentUser = getCurrentAuthenticatedUser();
        Page<Contest> page;

        if (currentUser.getRole() == Role.CANDIDATE) {
            // Candidates see only their assigned contests (PUBLISHED + ONGOING only by default)
            // DRAFT contests are never visible to candidates, even if explicitly requested
            List<ContestStatus> visibleStatuses = statusFilter == null
                    ? List.of(ContestStatus.PUBLISHED, ContestStatus.ONGOING)
                    : statusFilter == ContestStatus.DRAFT ? List.of() : List.of(statusFilter);
            if (visibleStatuses.isEmpty()) {
                return new PagedResponse<>(List.of(), pageable.getPageNumber(), pageable.getPageSize(), 0, 0);
            }
            page = contestRepository.findAllByCandidateIdAndStatusIn(
                    currentUser.getId(), visibleStatuses, pageable);
        } else {
            // Admin and Evaluator see all contests
            page = statusFilter != null
                    ? contestRepository.findByStatus(statusFilter, pageable)
                    : contestRepository.findAll(pageable);
        }

        List<ContestResponse> content = page.getContent().stream()
                .map(this::toContestResponse)
                .toList();

        return new PagedResponse<>(content, page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    // ─── Detail ───────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public ContestDetailResponse getContestDetail(UUID id) {
        User currentUser = getCurrentAuthenticatedUser();
        Contest contest = findContestById(id);

        // Candidates can only view contests they are assigned to
        if (currentUser.getRole() == Role.CANDIDATE) {
            boolean isAssigned = contestCandidateRepository
                    .existsByContestIdAndCandidateId(id, currentUser.getId());
            if (!isAssigned) {
                throw new AccessDeniedException("You are not assigned to this contest");
            }
            if (contest.getStatus() == ContestStatus.DRAFT) {
                throw new ResourceNotFoundException("Contest not found with id: " + id);
            }
        }

        List<UserSummaryResponse> candidates = null;

        // Only Admin and Evaluator see the candidate list in detail response
        if (currentUser.getRole() != Role.CANDIDATE) {
            candidates = contestCandidateRepository.findAllByContestId(id).stream()
                    .map(cc -> toUserSummary(cc.getCandidate()))
                    .toList();
        }

        long candidateCount = contestCandidateRepository.countByContestId(id);

        return new ContestDetailResponse(
                contest.getId(),
                contest.getTitle(),
                contest.getDescription(),
                contest.getStartTime(),
                contest.getEndTime(),
                contest.getDurationMinutes(),
                contest.getAllowedLanguages(),
                contest.getStatus(),
                candidateCount,
                contest.getCreatedAt(),
                candidates,
                contest.isResultsPublished(),
                contest.getResultsPublishedAt(),
                contest.isRandomizeQuestions(),
                contest.getQuestionsPerCandidate()
        );
    }

    // ─── Assign Candidates ────────────────────────────────────────────────────

    @Transactional
    public AssignCandidatesResult assignCandidates(UUID contestId, AssignCandidatesRequest request) {
        Contest contest = findContestById(contestId);
        User currentUser = getCurrentAuthenticatedUser();

        if (contest.getStatus() == ContestStatus.ONGOING || contest.getStatus() == ContestStatus.COMPLETED) {
            throw new InvalidStateException("Candidates cannot be assigned when contest is " + contest.getStatus());
        }

        int assignedCount = 0;
        int alreadyAssignedCount = 0;
        int notFoundCount = 0;
        List<UUID> failedIds = new ArrayList<>();

        for (UUID candidateId : request.candidateIds()) {
            Optional<User> candidateOpt = userRepository.findById(candidateId);

            if (candidateOpt.isEmpty()) {
                notFoundCount++;
                failedIds.add(candidateId);
                log.warn("Candidate with id {} not found during contest assignment", candidateId);
                continue;
            }

            User candidate = candidateOpt.get();

            if (candidate.getRole() != Role.CANDIDATE || !candidate.isActive()) {
                notFoundCount++;
                failedIds.add(candidateId);
                log.warn("User {} is not an active CANDIDATE — skipping assignment", candidateId);
                continue;
            }

            if (contestCandidateRepository.existsByContestIdAndCandidateId(contestId, candidateId)) {
                alreadyAssignedCount++;
                continue;
            }

            ContestCandidate cc = ContestCandidate.builder()
                    .contest(contest)
                    .candidate(candidate)
                    .build();
            contestCandidateRepository.save(cc);
            assignedCount++;
        }

        auditService.log(currentUser.getId(), "CANDIDATES_ASSIGNED", "CONTEST", contestId,
                String.format("%d candidates assigned to contest %s", assignedCount, contest.getTitle()));

        return new AssignCandidatesResult(assignedCount, alreadyAssignedCount, notFoundCount, failedIds);
    }

    // ─── Unassign Candidates ──────────────────────────────────────────────────

    @Transactional
    public UnassignCandidatesResult unassignCandidates(UUID contestId, UnassignCandidatesRequest request) {
        Contest contest = findContestById(contestId);
        User currentUser = getCurrentAuthenticatedUser();

        if (contest.getStatus() != ContestStatus.DRAFT) {
            throw new InvalidStateException("Candidates can only be unassigned from a DRAFT contest. Current status: " + contest.getStatus());
        }

        int removedCount = 0;
        int notAssignedCount = 0;

        for (UUID candidateId : request.candidateIds()) {
            Optional<ContestCandidate> assignment = contestCandidateRepository.findByContestIdAndCandidateId(contestId, candidateId);
            if (assignment.isEmpty()) {
                notAssignedCount++;
                continue;
            }
            contestCandidateRepository.delete(assignment.get());
            removedCount++;
        }

        auditService.log(currentUser.getId(), "CANDIDATES_UNASSIGNED", "CONTEST", contestId,
                String.format("%d candidates unassigned from contest %s", removedCount, contest.getTitle()));

        return new UnassignCandidatesResult(removedCount, notAssignedCount);
    }

    // ─── Get Assigned Candidates ──────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<UserSummaryResponse> getCandidates(UUID contestId) {
        findContestById(contestId); // existence check
        return contestCandidateRepository.findAllByContestId(contestId).stream()
                .map(cc -> toUserSummary(cc.getCandidate()))
                .toList();
    }

    // ─── Reuse / Duplicate Contest ─────────────────────────────────────────────

    /**
     * Clones any existing contest (DRAFT, PUBLISHED, ONGOING, or COMPLETED) as a new DRAFT contest.
     * Deep-copies the contest configuration (title copy, description, duration, allowed languages,
     * randomization settings) and all its questions (along with their test cases and MCQ options).
     * The schedule is initialized for tomorrow, candidate roster is empty, and status is DRAFT.
     */
    @Transactional
    public ContestResponse reuseContest(UUID id) {
        Contest original = findContestById(id);
        User currentUser = getCurrentAuthenticatedUser();

        Instant now = Instant.now();
        Instant defaultStart = now.plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);
        int duration = original.getDurationMinutes() > 0 ? original.getDurationMinutes() : 60;
        Instant defaultEnd = defaultStart.plus(Math.max(120, duration + 60), ChronoUnit.MINUTES);

        Contest copy = Contest.builder()
                .title(original.getTitle() + " (Copy)")
                .description(original.getDescription())
                .startTime(defaultStart)
                .endTime(defaultEnd)
                .durationMinutes(duration)
                .allowedLanguages(new ArrayList<>(original.getAllowedLanguages()))
                .status(ContestStatus.DRAFT)
                .randomizeQuestions(original.isRandomizeQuestions())
                .questionsPerCandidate(original.getQuestionsPerCandidate())
                .build();

        Contest savedContest = contestRepository.save(copy);

        // Deep copy questions
        List<Question> questions = questionRepository.findAllByContestIdOrderByOrderIndex(id);
        for (Question q : questions) {
            Question qCopy = Question.builder()
                    .contestId(savedContest.getId())
                    .subject(q.getSubject())
                    .sourceQuestion(q.getSourceQuestion() != null ? q.getSourceQuestion() : q)
                    .questionType(q.getQuestionType())
                    .title(q.getTitle())
                    .description(q.getDescription())
                    .difficulty(q.getDifficulty())
                    .points(q.getPoints())
                    .timeLimitMs(q.getTimeLimitMs())
                    .memoryLimitKb(q.getMemoryLimitKb())
                    .orderIndex(q.getOrderIndex())
                    .schemaSql(q.getSchemaSql())
                    .orderMatters(q.getOrderMatters())
                    .modelAnswer(q.getModelAnswer())
                    .build();

            Question savedQ = questionRepository.save(qCopy);

            // Deep copy test cases
            List<TestCase> testCases = testCaseRepository.findByQuestionIdOrderByOrderIndexAsc(q.getId());
            for (TestCase tc : testCases) {
                TestCase tcCopy = TestCase.builder()
                        .questionId(savedQ.getId())
                        .input(tc.getInput())
                        .expectedOutput(tc.getExpectedOutput())
                        .isSample(tc.isSample())
                        .weight(tc.getWeight())
                        .orderIndex(tc.getOrderIndex())
                        .build();
                testCaseRepository.save(tcCopy);
            }

            // Deep copy MCQ options
            if (q.getQuestionType() != null && q.getQuestionType().name().equals("MCQ")) {
                List<McqOption> options = mcqOptionRepository.findByQuestionIdOrderByOrderIndexAsc(q.getId());
                for (McqOption opt : options) {
                    McqOption optCopy = McqOption.builder()
                            .questionId(savedQ.getId())
                            .text(opt.getText())
                            .isCorrect(opt.isCorrect())
                            .orderIndex(opt.getOrderIndex())
                            .build();
                    mcqOptionRepository.save(optCopy);
                }
            }
        }

        auditService.log(currentUser.getId(), "CONTEST_REUSED", "CONTEST", savedContest.getId(),
                "Admin reused contest " + original.getTitle() + " -> " + savedContest.getTitle());
        log.info("Contest {} ({}) reused as {} by {}", id, original.getTitle(), savedContest.getId(), currentUser.getEmail());

        return toContestResponse(savedContest);
    }

    // ─── Scheduler Transition Methods (package-visible) ───────────────────────

    @Transactional
    public void transitionToOngoing(Contest contest) {
        contest.setStatus(ContestStatus.ONGOING);
        contestRepository.save(contest);
    }

    @Transactional
    public void transitionToCompleted(Contest contest) {
        contest.setStatus(ContestStatus.COMPLETED);
        contestRepository.save(contest);
        eventPublisher.publishEvent(new com.codepulse_backend.contest.event.ContestCompletedEvent(contest.getId()));
    }

    // ─── Private Helpers ──────────────────────────────────────────────────────

    private Contest findContestById(UUID id) {
        return contestRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Contest not found with id: " + id));
    }

    private User getCurrentAuthenticatedUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String email = auth.getName();
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("Authenticated user not found"));
    }

    private ContestResponse toContestResponse(Contest contest) {
        long candidateCount = contestCandidateRepository.countByContestId(contest.getId());
        return new ContestResponse(
                contest.getId(),
                contest.getTitle(),
                contest.getDescription(),
                contest.getStartTime(),
                contest.getEndTime(),
                contest.getDurationMinutes(),
                contest.getAllowedLanguages(),
                contest.getStatus(),
                candidateCount,
                contest.getCreatedAt(),
                contest.isResultsPublished(),
                contest.getResultsPublishedAt(),
                contest.isRandomizeQuestions(),
                contest.getQuestionsPerCandidate()
        );
    }

    private UserSummaryResponse toUserSummary(User user) {
        return new UserSummaryResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                user.getRole(),
                user.isActive(),
                user.getCreatedAt(),
                user.getRollNumber(),
                user.getYear(),
                user.getBranch(),
                user.getDivision(),
                user.getBatch()
        );
    }
}
