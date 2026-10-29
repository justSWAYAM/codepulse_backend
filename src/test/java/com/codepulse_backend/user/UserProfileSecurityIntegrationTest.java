package com.codepulse_backend.user;

import com.codepulse_backend.auth.service.JwtService;
import com.codepulse_backend.common.enums.Role;
import com.codepulse_backend.user.dto.ChangePasswordRequest;
import com.codepulse_backend.user.dto.UpdateOwnProfileRequest;
import com.codepulse_backend.user.dto.UpdateUserRequest;
import com.codepulse_backend.user.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UserProfileSecurityIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    private User candidate;
    private User admin;
    private String candidateToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(springSecurity())
                .build();

        userRepository.deleteAll();

        candidate = userRepository.save(User.builder()
                .email("student@codepulse.dev")
                .fullName("Student User")
                .passwordHash(passwordEncoder.encode("Student@123"))
                .role(Role.CANDIDATE)
                .rollNumber("99001")
                .isActive(true)
                .build());

        admin = userRepository.save(User.builder()
                .email("admin@codepulse.dev")
                .fullName("Admin User")
                .passwordHash(passwordEncoder.encode("Admin@123"))
                .role(Role.ADMIN)
                .isActive(true)
                .build());

        candidateToken = jwtService.generateAccessToken(candidate);
        adminToken = jwtService.generateAccessToken(admin);
    }

    @Test
    @DisplayName("Candidate cannot update own profile (returns 403 Forbidden)")
    void candidateCannotUpdateOwnProfile() throws Exception {
        UpdateOwnProfileRequest request = new UpdateOwnProfileRequest("New Candidate Name");

        mockMvc.perform(put("/api/users/me")
                        .header("Authorization", "Bearer " + candidateToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());

        User fresh = userRepository.findById(candidate.getId()).orElseThrow();
        assertThat(fresh.getFullName()).isEqualTo("Student User");
    }

    @Test
    @DisplayName("Candidate cannot change own password (returns 403 Forbidden)")
    void candidateCannotChangeOwnPassword() throws Exception {
        ChangePasswordRequest request = new ChangePasswordRequest("Student@123", "NewPassword@123");

        mockMvc.perform(patch("/api/users/me/password")
                        .header("Authorization", "Bearer " + candidateToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Admin can update own profile (returns 200 OK)")
    void adminCanUpdateOwnProfile() throws Exception {
        UpdateOwnProfileRequest request = new UpdateOwnProfileRequest("Updated Admin Name");

        mockMvc.perform(put("/api/users/me")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Updated Admin Name"));

        User fresh = userRepository.findById(admin.getId()).orElseThrow();
        assertThat(fresh.getFullName()).isEqualTo("Updated Admin Name");
    }

    @Test
    @DisplayName("Admin can update user and reset password directly")
    void adminCanResetCandidatePassword() throws Exception {
        UpdateUserRequest request = new UpdateUserRequest(
                Role.CANDIDATE,
                true,
                "Student User",
                null,
                null,
                null,
                null,
                "99001",
                "ResetPassword@123"
        );

        mockMvc.perform(put("/api/users/" + candidate.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        User fresh = userRepository.findById(candidate.getId()).orElseThrow();
        assertThat(passwordEncoder.matches("ResetPassword@123", fresh.getPasswordHash())).isTrue();
    }
}
