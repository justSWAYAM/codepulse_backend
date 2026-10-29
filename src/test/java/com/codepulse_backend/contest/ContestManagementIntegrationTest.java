package com.codepulse_backend.contest;

import com.codepulse_backend.auth.service.JwtService;
import com.codepulse_backend.common.enums.ContestStatus;
import com.codepulse_backend.common.enums.Difficulty;
import com.codepulse_backend.common.enums.QuestionType;
import com.codepulse_backend.common.enums.Role;
import com.codepulse_backend.contest.entity.Contest;
import com.codepulse_backend.contest.entity.ContestCandidate;
import com.codepulse_backend.contest.repository.ContestCandidateRepository;
import com.codepulse_backend.contest.repository.ContestRepository;
import com.codepulse_backend.question.entity.McqOption;
import com.codepulse_backend.question.entity.Question;
import com.codepulse_backend.question.repository.McqOptionRepository;
import com.codepulse_backend.question.repository.QuestionRepository;
import com.codepulse_backend.session.AssessmentSession;
import com.codepulse_backend.session.AssessmentSessionRepository;
import com.codepulse_backend.session.SessionStatus;
import com.codepulse_backend.testcase.entity.TestCase;
import com.codepulse_backend.testcase.repository.TestCaseRepository;
import com.codepulse_backend.user.User;
import com.codepulse_backend.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
class ContestManagementIntegrationTest {

    @Autowired private WebApplicationContext context;
    @Autowired private UserRepository userRepository;
    @Autowired private ContestRepository contestRepository;
    @Autowired private ContestCandidateRepository contestCandidateRepository;
    @Autowired private QuestionRepository questionRepository;
    @Autowired private McqOptionRepository mcqOptionRepository;
    @Autowired private TestCaseRepository testCaseRepository;
    @Autowired private AssessmentSessionRepository assessmentSessionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtService jwtService;

    private MockMvc mockMvc;
    private User admin;
    private User candidate;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        cleanUp();
        admin = saveUser("admin-mgmt@codepulse.dev", Role.ADMIN);
        candidate = saveUser("cand-mgmt@codepulse.dev", Role.CANDIDATE);
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM result_question_scores");
        jdbcTemplate.update("DELETE FROM manual_evaluations");
        jdbcTemplate.update("DELETE FROM results");
        jdbcTemplate.update("DELETE FROM submission_test_case_results");
        jdbcTemplate.update("DELETE FROM submissions");
        jdbcTemplate.update("DELETE FROM assessment_sessions");
        mcqOptionRepository.deleteAll();
        testCaseRepository.deleteAll();
        questionRepository.deleteAll();
        contestCandidateRepository.deleteAll();
        contestRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("assignCandidates is rejected with 422 when contest is ONGOING")
    void assignCandidates_whenOngoing_isRejected() throws Exception {
        Contest contest = saveContest(ContestStatus.ONGOING);

        mockMvc.perform(post("/api/contests/" + contest.getId() + "/candidates")
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateIds\":[\"" + candidate.getId() + "\"]}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("INVALID_STATE: Candidates cannot be assigned when contest is ONGOING"));
    }

    @Test
    @DisplayName("assignCandidates is rejected with 422 when contest is COMPLETED")
    void assignCandidates_whenCompleted_isRejected() throws Exception {
        Contest contest = saveContest(ContestStatus.COMPLETED);

        mockMvc.perform(post("/api/contests/" + contest.getId() + "/candidates")
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateIds\":[\"" + candidate.getId() + "\"]}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("INVALID_STATE: Candidates cannot be assigned when contest is COMPLETED"));
    }

    @Test
    @DisplayName("assignCandidates succeeds when contest is DRAFT or PUBLISHED")
    void assignCandidates_whenDraftOrPublished_succeeds() throws Exception {
        Contest draftContest = saveContest(ContestStatus.DRAFT);

        mockMvc.perform(post("/api/contests/" + draftContest.getId() + "/candidates")
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidateIds\":[\"" + candidate.getId() + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignedCount").value(1));

        assertThat(contestCandidateRepository.existsByContestIdAndCandidateId(draftContest.getId(), candidate.getId())).isTrue();
    }

    @Test
    @DisplayName("deleteContest is rejected with 422 when contest is ONGOING (live)")
    void deleteContest_whenOngoing_isRejected() throws Exception {
        Contest ongoing = saveContest(ContestStatus.ONGOING);

        mockMvc.perform(delete("/api/contests/" + ongoing.getId())
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("INVALID_STATE: Cannot delete a contest while it is live. Wait for it to complete or end it first."));

        assertThat(contestRepository.existsById(ongoing.getId())).isTrue();
    }

    @Test
    @DisplayName("deleteContest succeeds for COMPLETED contest with exam sessions and results")
    void deleteContest_whenCompletedWithSessions_succeeds() throws Exception {
        Contest completed = saveContest(ContestStatus.COMPLETED);

        // Assign candidate
        ContestCandidate cc = contestCandidateRepository.save(ContestCandidate.builder()
                .contest(completed)
                .candidate(candidate)
                .build());

        // Question & Test Case
        Question q = questionRepository.save(Question.builder()
                .contestId(completed.getId())
                .title("Sample DSA")
                .description("Desc")
                .difficulty(Difficulty.EASY)
                .points(100)
                .timeLimitMs(2000)
                .memoryLimitKb(262144)
                .orderIndex(1)
                .build());
        testCaseRepository.save(TestCase.builder()
                .questionId(q.getId())
                .input("1")
                .expectedOutput("1")
                .isSample(true)
                .weight(10)
                .orderIndex(1)
                .build());

        // Assessment Session
        AssessmentSession session = new AssessmentSession();
        session.setContestId(completed.getId());
        session.setCandidateId(candidate.getId());
        session.setStartedAt(Instant.now().minus(2, ChronoUnit.HOURS));
        session.setEndsAt(Instant.now().minus(1, ChronoUnit.HOURS));
        session.setStatus(SessionStatus.SUBMITTED);
        assessmentSessionRepository.save(session);

        // Delete contest
        mockMvc.perform(delete("/api/contests/" + completed.getId())
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Contest deleted successfully"));

        assertThat(contestRepository.existsById(completed.getId())).isFalse();
        assertThat(assessmentSessionRepository.existsByContestId(completed.getId())).isFalse();
        assertThat(questionRepository.countByContestId(completed.getId())).isEqualTo(0);
    }

    @Test
    @DisplayName("reuseContest clones configuration, questions, test cases and options into DRAFT")
    void reuseContest_deepCopiesAllContent_asDraft() throws Exception {
        Contest completed = saveContest(ContestStatus.COMPLETED);

        // Add DSA question with test cases
        Question dsa = questionRepository.save(Question.builder()
                .contestId(completed.getId())
                .questionType(QuestionType.DSA)
                .title("Two Sum")
                .description("Find target sum")
                .difficulty(Difficulty.MEDIUM)
                .points(50)
                .timeLimitMs(1000)
                .memoryLimitKb(128000)
                .orderIndex(1)
                .build());
        testCaseRepository.save(TestCase.builder()
                .questionId(dsa.getId())
                .input("2 7 11 15\n9")
                .expectedOutput("0 1")
                .isSample(true)
                .weight(50)
                .orderIndex(1)
                .build());

        // Add MCQ question with options
        Question mcq = questionRepository.save(Question.builder()
                .contestId(completed.getId())
                .questionType(QuestionType.MCQ)
                .title("Java Concept")
                .description("Which is immutable?")
                .difficulty(Difficulty.EASY)
                .points(20)
                .timeLimitMs(500)
                .memoryLimitKb(64000)
                .orderIndex(2)
                .build());
        mcqOptionRepository.save(McqOption.builder()
                .questionId(mcq.getId())
                .text("String")
                .isCorrect(true)
                .orderIndex(1)
                .build());
        mcqOptionRepository.save(McqOption.builder()
                .questionId(mcq.getId())
                .text("StringBuilder")
                .isCorrect(false)
                .orderIndex(2)
                .build());

        // Execute reuse
        String responseJson = mockMvc.perform(post("/api/contests/" + completed.getId() + "/reuse")
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.title").value(completed.getTitle() + " (Copy)"))
                .andExpect(jsonPath("$.data.candidateCount").value(0))
                .andReturn().getResponse().getContentAsString();

        // Verify cloned contest in DB
        List<Contest> allContests = contestRepository.findAll();
        Contest cloned = allContests.stream()
                .filter(c -> c.getTitle().equals(completed.getTitle() + " (Copy)"))
                .findFirst().orElseThrow();

        assertThat(cloned.getStatus()).isEqualTo(ContestStatus.DRAFT);
        assertThat(cloned.getStartTime()).isAfter(Instant.now());
        assertThat(cloned.getDurationMinutes()).isEqualTo(completed.getDurationMinutes());

        // Verify questions copied
        List<Question> clonedQuestions = questionRepository.findAllByContestIdOrderByOrderIndex(cloned.getId());
        assertThat(clonedQuestions).hasSize(2);

        Question clonedDsa = clonedQuestions.get(0);
        assertThat(clonedDsa.getTitle()).isEqualTo("Two Sum");
        assertThat(clonedDsa.getId()).isNotEqualTo(dsa.getId());
        List<TestCase> clonedTcs = testCaseRepository.findByQuestionIdOrderByOrderIndexAsc(clonedDsa.getId());
        assertThat(clonedTcs).hasSize(1);
        assertThat(clonedTcs.get(0).getInput()).isEqualTo("2 7 11 15\n9");

        Question clonedMcq = clonedQuestions.get(1);
        assertThat(clonedMcq.getTitle()).isEqualTo("Java Concept");
        assertThat(clonedMcq.getId()).isNotEqualTo(mcq.getId());
        List<McqOption> clonedOpts = mcqOptionRepository.findByQuestionIdOrderByOrderIndexAsc(clonedMcq.getId());
        assertThat(clonedOpts).hasSize(2);
        assertThat(clonedOpts.get(0).getText()).isEqualTo("String");
        assertThat(clonedOpts.get(0).isCorrect()).isTrue();
    }

    private Contest saveContest(ContestStatus status) {
        return contestRepository.save(Contest.builder()
                .title("Contest " + UUID.randomUUID())
                .startTime(Instant.now().plus(1, ChronoUnit.DAYS))
                .endTime(Instant.now().plus(2, ChronoUnit.DAYS))
                .durationMinutes(90)
                .allowedLanguages(List.of("java", "python"))
                .status(status)
                .build());
    }

    private User saveUser(String email, Role role) {
        return userRepository.save(User.builder()
                .fullName(role.name() + " User")
                .email(email)
                .passwordHash("hashed")
                .role(role)
                .isActive(true)
                .build());
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateAccessToken(user);
    }
}
