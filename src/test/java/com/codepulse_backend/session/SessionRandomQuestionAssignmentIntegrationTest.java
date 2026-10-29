package com.codepulse_backend.session;

import com.codepulse_backend.auth.service.JwtService;
import com.codepulse_backend.common.audit.AuditLogRepository;
import com.codepulse_backend.common.enums.ContestStatus;
import com.codepulse_backend.common.enums.Difficulty;
import com.codepulse_backend.common.enums.Role;
import com.codepulse_backend.contest.entity.Contest;
import com.codepulse_backend.contest.entity.ContestCandidate;
import com.codepulse_backend.contest.repository.ContestCandidateRepository;
import com.codepulse_backend.contest.repository.ContestRepository;
import com.codepulse_backend.contest.service.ContestService;
import com.codepulse_backend.question.entity.Question;
import com.codepulse_backend.question.repository.QuestionRepository;
import com.codepulse_backend.question.service.QuestionService;
import com.codepulse_backend.result.entity.Result;
import com.codepulse_backend.result.repository.ResultQuestionScoreRepository;
import com.codepulse_backend.result.repository.ResultRepository;
import com.codepulse_backend.result.service.ResultService;
import com.codepulse_backend.user.User;
import com.codepulse_backend.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class SessionRandomQuestionAssignmentIntegrationTest {

    @Autowired private WebApplicationContext context;
    @Autowired private UserRepository userRepository;
    @Autowired private ContestRepository contestRepository;
    @Autowired private ContestCandidateRepository contestCandidateRepository;
    @Autowired private AssessmentSessionRepository sessionRepository;
    @Autowired private SessionAssignedQuestionRepository sessionAssignedQuestionRepository;
    @Autowired private SessionQuestionChangeRepository sessionQuestionChangeRepository;
    @Autowired private QuestionRepository questionRepository;
    @Autowired private ResultRepository resultRepository;
    @Autowired private ResultQuestionScoreRepository resultQuestionScoreRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private JwtService jwtService;
    @Autowired private ContestService contestService;
    @Autowired private QuestionService questionService;
    @Autowired private ResultService resultService;

    private MockMvc mockMvc;
    private User candidate1;
    private User candidate2;
    private User admin;
    private User evaluator;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        cleanUp();
        candidate1 = saveUser("cand1@codepulse.dev", Role.CANDIDATE);
        candidate2 = saveUser("cand2@codepulse.dev", Role.CANDIDATE);
        admin = saveUser("admin-rnd@codepulse.dev", Role.ADMIN);
        evaluator = saveUser("eval-rnd@codepulse.dev", Role.EVALUATOR);
    }

    @AfterEach
    void cleanUp() {
        resultQuestionScoreRepository.deleteAll();
        resultRepository.deleteAll();
        sessionQuestionChangeRepository.deleteAll();
        sessionAssignedQuestionRepository.deleteAll();
        sessionRepository.deleteAll();
        questionRepository.deleteAll();
        contestCandidateRepository.deleteAll();
        contestRepository.deleteAll();
        auditLogRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("Random assignment: candidates get exactly N random questions from pool, stable on resume")
    void candidateReceivesRandomQuestionsAndStableOnResume() throws Exception {
        Contest contest = Contest.builder()
                .title("Random Algorithm Exam")
                .startTime(Instant.now().minus(10, ChronoUnit.MINUTES))
                .endTime(Instant.now().plus(60, ChronoUnit.MINUTES))
                .durationMinutes(60)
                .allowedLanguages(List.of("JAVA", "PYTHON"))
                .status(ContestStatus.ONGOING)
                .randomizeQuestions(true)
                .questionsPerCandidate(2)
                .build();
        contest = contestRepository.save(contest);

        contestCandidateRepository.save(ContestCandidate.builder().contest(contest).candidate(candidate1).build());
        contestCandidateRepository.save(ContestCandidate.builder().contest(contest).candidate(candidate2).build());

        List<Question> pool = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            Question q = Question.builder()
                    .contestId(contest.getId())
                    .title("Question " + i)
                    .description("Solve problem " + i)
                    .difficulty(Difficulty.MEDIUM)
                    .points(100)
                    .timeLimitMs(2000)
                    .memoryLimitKb(262144)
                    .orderIndex(i)
                    .build();
            pool.add(questionRepository.save(q));
        }

        mockMvc.perform(post("/api/contests/{id}/session/start", contest.getId())
                        .header("Authorization", bearer(candidate1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("IN_PROGRESS"));

        AssessmentSession session1 = sessionRepository.findByContestIdAndCandidateId(contest.getId(), candidate1.getId()).orElseThrow();
        List<SessionAssignedQuestion> assigned1 = sessionAssignedQuestionRepository.findAllBySessionIdOrderByAssignedOrderAsc(session1.getId());
        assertThat(assigned1).hasSize(2);

        mockMvc.perform(get("/api/contests/{id}/questions", contest.getId())
                        .header("Authorization", bearer(candidate1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        mockMvc.perform(post("/api/contests/{id}/session/start", contest.getId())
                        .header("Authorization", bearer(candidate1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resumed").value(true));

        List<SessionAssignedQuestion> assigned1AfterResume = sessionAssignedQuestionRepository.findAllBySessionIdOrderByAssignedOrderAsc(session1.getId());
        assertThat(assigned1AfterResume).hasSize(2);
        assertThat(assigned1AfterResume.get(0).getQuestionId()).isEqualTo(assigned1.get(0).getQuestionId());
        assertThat(assigned1AfterResume.get(1).getQuestionId()).isEqualTo(assigned1.get(1).getQuestionId());

        UUID unassignedQuestionId = pool.stream()
                .map(Question::getId)
                .filter(id -> !id.equals(assigned1.get(0).getQuestionId()) && !id.equals(assigned1.get(1).getQuestionId()))
                .findFirst()
                .orElseThrow();

        mockMvc.perform(get("/api/contests/{id}/questions/{qid}", contest.getId(), unassignedQuestionId)
                        .header("Authorization", bearer(candidate1)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/contests/{id}/questions/{qid}", contest.getId(), assigned1.get(0).getQuestionId())
                        .header("Authorization", bearer(candidate1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(assigned1.get(0).getQuestionId().toString()));
    }

    @Test
    @DisplayName("Live question change: Evaluator/Admin views assignments and swaps question with -5 penalty")
    void liveQuestionSwapAndPenaltyEnforcement() throws Exception {
        Contest contest = Contest.builder()
                .title("Live Random Contest")
                .startTime(Instant.now().minus(10, ChronoUnit.MINUTES))
                .endTime(Instant.now().plus(60, ChronoUnit.MINUTES))
                .durationMinutes(60)
                .allowedLanguages(List.of("JAVA", "PYTHON"))
                .status(ContestStatus.ONGOING)
                .randomizeQuestions(true)
                .questionsPerCandidate(2)
                .build();
        contest = contestRepository.save(contest);

        contestCandidateRepository.save(ContestCandidate.builder().contest(contest).candidate(candidate1).build());

        List<Question> pool = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            Question q = Question.builder()
                    .contestId(contest.getId())
                    .title("Problem " + i)
                    .description("Solve problem " + i)
                    .difficulty(Difficulty.MEDIUM)
                    .points(50)
                    .timeLimitMs(2000)
                    .memoryLimitKb(262144)
                    .orderIndex(i)
                    .build();
            pool.add(questionRepository.save(q));
        }

        // Candidate starts session
        mockMvc.perform(post("/api/contests/{id}/session/start", contest.getId())
                        .header("Authorization", bearer(candidate1)))
                .andExpect(status().isOk());

        AssessmentSession session = sessionRepository.findByContestIdAndCandidateId(contest.getId(), candidate1.getId()).orElseThrow();
        List<SessionAssignedQuestion> initialAssigned = sessionAssignedQuestionRepository.findAllBySessionIdOrderByAssignedOrderAsc(session.getId());
        assertThat(initialAssigned).hasSize(2);

        UUID currentQuestionId = initialAssigned.get(0).getQuestionId();
        UUID unassignedQuestionId = pool.stream()
                .map(Question::getId)
                .filter(id -> !id.equals(initialAssigned.get(0).getQuestionId()) && !id.equals(initialAssigned.get(1).getQuestionId()))
                .findFirst()
                .orElseThrow();

        // 1. Staff queries candidate assignments
        mockMvc.perform(get("/api/contests/{id}/session/candidate-assignments", contest.getId())
                        .header("Authorization", bearer(evaluator)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].candidateId").value(candidate1.getId().toString()))
                .andExpect(jsonPath("$.data[0].assignedQuestions.length()").value(2))
                .andExpect(jsonPath("$.data[0].availablePoolQuestions.length()").value(2))
                .andExpect(jsonPath("$.data[0].questionChangeCount").value(0))
                .andExpect(jsonPath("$.data[0].questionChangePenalty").value(0));

        // 2. Candidate attempts to change question -> 403 Forbidden
        mockMvc.perform(post("/api/contests/{id}/session/{sessionId}/change-question", contest.getId(), session.getId())
                        .header("Authorization", bearer(candidate1))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(String.format("{\"currentQuestionId\":\"%s\",\"newQuestionId\":\"%s\"}", currentQuestionId, unassignedQuestionId)))
                .andExpect(status().isForbidden());

        // 3. Evaluator swaps question
        mockMvc.perform(post("/api/contests/{id}/session/{sessionId}/change-question", contest.getId(), session.getId())
                        .header("Authorization", bearer(evaluator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(String.format("{\"currentQuestionId\":\"%s\",\"newQuestionId\":\"%s\",\"reason\":\"Student requested alternate\"}", currentQuestionId, unassignedQuestionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.questionChangeCount").value(1))
                .andExpect(jsonPath("$.data.questionChangePenalty").value(5.0));

        // 4. Verify DB changes
        AssessmentSession updatedSession = sessionRepository.findById(session.getId()).orElseThrow();
        assertThat(updatedSession.getQuestionChangeCount()).isEqualTo(1);
        assertThat(updatedSession.getQuestionChangePenalty()).isEqualByComparingTo(new BigDecimal("5.00"));

        List<SessionAssignedQuestion> newAssigned = sessionAssignedQuestionRepository.findAllBySessionIdOrderByAssignedOrderAsc(session.getId());
        assertThat(newAssigned).hasSize(2);
        assertThat(newAssigned.stream().map(SessionAssignedQuestion::getQuestionId).toList()).contains(unassignedQuestionId);
        assertThat(newAssigned.stream().map(SessionAssignedQuestion::getQuestionId).toList()).doesNotContain(currentQuestionId);

        List<SessionQuestionChange> changes = sessionQuestionChangeRepository.findAllBySessionIdOrderByCreatedAtAsc(session.getId());
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).getOldQuestionId()).isEqualTo(currentQuestionId);
        assertThat(changes.get(0).getNewQuestionId()).isEqualTo(unassignedQuestionId);
        assertThat(changes.get(0).getPenaltyApplied()).isEqualByComparingTo(new BigDecimal("5.00"));

        // 5. Candidate submits exam -> Result is computed with -5.00 penalty applied
        mockMvc.perform(post("/api/contests/{id}/session/submit", contest.getId())
                        .header("Authorization", bearer(candidate1)))
                .andExpect(status().isOk());

        // Manually trigger recompute to verify result calculation
        resultService.recomputeCandidate(contest.getId(), candidate1.getId());

        Result result = resultRepository.findByContestIdAndCandidateId(contest.getId(), candidate1.getId()).orElseThrow();
        assertThat(result.getQuestionChangeCount()).isEqualTo(1);
        assertThat(result.getPenaltyScore()).isEqualByComparingTo(new BigDecimal("5.00"));
        // Since candidate scored 0 auto score, total score = 0 - 5 = -5.00
        assertThat(result.getTotalScore()).isEqualByComparingTo(new BigDecimal("-5.00"));
    }

    @Test
    @DisplayName("Candidate can subscribe to live session SSE stream via query token")
    void candidateCanSubscribeLiveSseEvents() throws Exception {
        Contest contest = createAndPublishRandomContest(2);

        // Candidate 1 starts session
        mockMvc.perform(post("/api/contests/{id}/session/start", contest.getId())
                        .header("Authorization", bearer(candidate1)))
                .andExpect(status().isOk());

        AssessmentSession session1 = sessionRepository.findByContestIdAndCandidateId(contest.getId(), candidate1.getId()).orElseThrow();

        String token1 = jwtService.generateAccessToken(candidate1);

        // 1. Candidate 1 connects using query param token
        mockMvc.perform(get("/api/contests/{id}/session/{sessionId}/live", contest.getId(), session1.getId())
                        .param("token", token1)
                        .accept(MediaType.TEXT_EVENT_STREAM_VALUE))
                .andExpect(status().isOk());

        // 2. Candidate 2 attempts to connect to Candidate 1's session -> 403 Forbidden
        String token2 = jwtService.generateAccessToken(candidate2);
        mockMvc.perform(get("/api/contests/{id}/session/{sessionId}/live", contest.getId(), session1.getId())
                        .param("token", token2)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isForbidden());
    }

    private Contest createAndPublishRandomContest(int questionsPerCandidate) {
        Contest contest = Contest.builder()
                .title("Live Random Contest")
                .startTime(Instant.now().minus(10, ChronoUnit.MINUTES))
                .endTime(Instant.now().plus(60, ChronoUnit.MINUTES))
                .durationMinutes(60)
                .allowedLanguages(List.of("JAVA", "PYTHON"))
                .status(ContestStatus.ONGOING)
                .randomizeQuestions(true)
                .questionsPerCandidate(questionsPerCandidate)
                .build();
        contest = contestRepository.save(contest);

        contestCandidateRepository.save(ContestCandidate.builder().contest(contest).candidate(candidate1).build());
        contestCandidateRepository.save(ContestCandidate.builder().contest(contest).candidate(candidate2).build());

        for (int i = 1; i <= 4; i++) {
            Question q = Question.builder()
                    .contestId(contest.getId())
                    .title("Question " + i)
                    .description("Solve problem " + i)
                    .difficulty(Difficulty.MEDIUM)
                    .points(100)
                    .timeLimitMs(2000)
                    .memoryLimitKb(262144)
                    .orderIndex(i)
                    .build();
            questionRepository.save(q);
        }
        return contest;
    }

    private User saveUser(String email, Role role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName("Test " + role);
        u.setPasswordHash("$2a$10$dummyHashToSatisfyNotNullConstraints");
        u.setRole(role);
        u.setActive(true);
        return userRepository.save(u);
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateAccessToken(user);
    }
}
