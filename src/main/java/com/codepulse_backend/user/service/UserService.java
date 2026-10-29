package com.codepulse_backend.user.service;

import com.codepulse_backend.common.audit.AuditService;
import com.codepulse_backend.common.dto.PagedResponse;
import com.codepulse_backend.common.enums.Role;
import com.codepulse_backend.auth.repository.RefreshTokenRepository;
import com.codepulse_backend.common.exception.ConflictException;
import com.codepulse_backend.common.exception.DuplicateResourceException;
import com.codepulse_backend.common.exception.InvalidStateException;
import com.codepulse_backend.common.exception.ResourceNotFoundException;
import com.codepulse_backend.common.exception.UnauthorizedException;
import com.codepulse_backend.common.util.CsvImportService;
import com.codepulse_backend.result.service.ResultService;
import com.codepulse_backend.user.User;
import com.codepulse_backend.user.dto.*;
import com.codepulse_backend.user.repository.UserDeletionRepository;
import com.codepulse_backend.user.repository.UserRepository;
import com.codepulse_backend.user.repository.UserSpecification;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.apache.commons.csv.CSVRecord;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final CsvImportService csvImportService; // Added injection
    private final Validator validator;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UserDeletionRepository userDeletionRepository;
    private final ResultService resultService;

    @Transactional
    public UserSummaryResponse createUser(CreateUserRequest request) {
        String email = request.email().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new DuplicateResourceException("User with email " + email + " already exists");
        }
        if (request.rollNumber() != null && userRepository.existsByRollNumber(request.rollNumber())) {
            throw new DuplicateResourceException("User with roll number " + request.rollNumber() + " already exists");
        }

        User user = User.builder()
                .email(email)
                .fullName(request.fullName())
                .role(request.role())
                .passwordHash(passwordEncoder.encode(request.password()))
                .isActive(true)
                .year(request.year())
                .branch(request.branch())
                .division(request.division())
                .batch(request.batch())
                .rollNumber(request.rollNumber())
                .build();

        User savedUser = userRepository.save(user);

        User admin = getCurrentAuthenticatedUser();
        auditService.log(admin.getId(), "USER_CREATED", "USER", savedUser.getId(), "Admin created user: " + savedUser.getEmail());

        return mapToSummary(savedUser);
    }

    @Transactional
    public UserSummaryResponse updateUser(UUID id, UpdateUserRequest request) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));

        guardAdminRemoval(user, request.role() == Role.ADMIN && request.isActive());

        user.setRole(request.role());
        user.setActive(request.isActive());
        
        if (request.fullName() != null) user.setFullName(request.fullName());
        if (request.year() != null) user.setYear(request.year());
        if (request.branch() != null) user.setBranch(request.branch());
        if (request.division() != null) user.setDivision(request.division());
        if (request.batch() != null) user.setBatch(request.batch());
        if (request.rollNumber() != null && !request.rollNumber().equals(user.getRollNumber())) {
            if (userRepository.existsByRollNumber(request.rollNumber())) {
                throw new DuplicateResourceException("User with roll number " + request.rollNumber() + " already exists");
            }
            user.setRollNumber(request.rollNumber());
        }

        if (request.password() != null && !request.password().isBlank()) {
            user.setPasswordHash(passwordEncoder.encode(request.password()));
            refreshTokenRepository.deleteAllByUserId(user.getId());
        }

        User updatedUser = userRepository.save(user);

        User admin = getCurrentAuthenticatedUser();
        auditService.log(admin.getId(), "USER_UPDATED", "USER", updatedUser.getId(), "Admin updated user: " + updatedUser.getEmail());

        return mapToSummary(updatedUser);
    }

    @Transactional
    public UserSummaryResponse updateOwnProfile(UpdateOwnProfileRequest request) {
        User user = getCurrentAuthenticatedUser();
        if (user.getRole() == Role.CANDIDATE) {
            throw new AccessDeniedException("Candidates are not permitted to modify their profile information");
        }
        user.setFullName(request.fullName());

        User updatedUser = userRepository.save(user);
        return mapToSummary(updatedUser);
    }

    @Transactional
    public void changePassword(ChangePasswordRequest request) {
        User user = getCurrentAuthenticatedUser();
        if (user.getRole() == Role.CANDIDATE) {
            throw new AccessDeniedException("Candidates are not permitted to change their password");
        }

        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new UnauthorizedException("Current password is incorrect");
        }

        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        userRepository.save(user);

        // A stolen refresh cookie must stop working once the password changes
        refreshTokenRepository.deleteAllByUserId(user.getId());

        auditService.log(user.getId(), "PASSWORD_CHANGED", "USER", user.getId(), "User changed password");
    }

    @Transactional
    public UserSummaryResponse deactivateUser(UUID id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));

        guardAdminRemoval(user, false);

        user.setActive(false);
        refreshTokenRepository.deleteAllByUserId(user.getId());
        User updatedUser = userRepository.save(user);

        User admin = getCurrentAuthenticatedUser();
        auditService.log(admin.getId(), "USER_DEACTIVATED", "USER", updatedUser.getId(), "Admin deactivated user: " + user.getEmail());

        return mapToSummary(updatedUser);
    }

    @Transactional
    public UserSummaryResponse reactivateUser(UUID id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));

        user.setActive(true);
        User updatedUser = userRepository.save(user);

        User admin = getCurrentAuthenticatedUser();
        auditService.log(admin.getId(), "USER_REACTIVATED", "USER", updatedUser.getId(), "Admin reactivated user: " + user.getEmail());

        return mapToSummary(updatedUser);
    }

    /**
     * Hard delete. A candidate's enrolments, sessions, submissions and results go with the
     * account; anyone whose content other users depend on must be deactivated instead.
     */
    @Transactional
    public void deleteUser(UUID id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));

        User admin = getCurrentAuthenticatedUser();
        if (user.getId().equals(admin.getId())) {
            throw new InvalidStateException("You cannot delete your own account");
        }
        guardAdminRemoval(user, false);

        if (userDeletionRepository.isInAssessment(id)) {
            throw new ConflictException("USER_IN_ASSESSMENT",
                    "User has an assessment in progress or a submission being judged. Try again once it finishes");
        }
        if (userDeletionRepository.hasAuthoredContent(id)) {
            throw new ConflictException("USER_HAS_AUTHORED_CONTENT",
                    "User has created contests, questions, test cases or evaluations. Deactivate the user instead");
        }

        resultService.removeCandidateResults(id);
        userDeletionRepository.deleteUserAndAssessmentData(id);

        auditService.log(admin.getId(), "USER_DELETED", "USER", id, "Admin deleted user: " + user.getEmail());
    }

    @Transactional(readOnly = true)
    public PagedResponse<UserSummaryResponse> getUsers(Role role, Boolean isActive, String search, Pageable pageable) {
        Page<User> userPage = userRepository.findAll(UserSpecification.withFilters(role, isActive, search), pageable);

        List<UserSummaryResponse> content = userPage.getContent().stream()
                .map(this::mapToSummary)
                .toList();

        return new PagedResponse<UserSummaryResponse>(
                content,
                userPage.getNumber(),
                userPage.getSize(),
                userPage.getTotalElements(),
                userPage.getTotalPages()
        );
    }

    @Transactional(readOnly = true)
    public UserSummaryResponse getCurrentUser() {
        return mapToSummary(getCurrentAuthenticatedUser());
    }

    @Transactional
    public BulkImportResult bulkImportUsers(MultipartFile file) {
        return csvImportService.process(
                file,
                (CSVRecord record) -> {
                    // Map raw CSVRecord to CreateUserRequest
                    if (record.size() < 4) {
                        throw new IllegalArgumentException("Expected at least 4 columns (Email, FullName, Role, Password)");
                    }
                    Integer year = null;
                    String branch = null;
                    String division = null;
                    String batch = null;
                    String rollNumber = null;

                    if (record.size() >= 5 && !record.get(4).trim().isEmpty()) {
                        try {
                            year = Integer.parseInt(record.get(4).trim());
                        } catch (NumberFormatException e) {
                            throw new IllegalArgumentException("year must be a number, got '" + record.get(4).trim() + "'");
                        }
                    }
                    if (record.size() >= 6) branch = record.get(5).trim().isEmpty() ? null : record.get(5).trim();
                    if (record.size() >= 7) division = record.get(6).trim().isEmpty() ? null : record.get(6).trim();
                    if (record.size() >= 8) batch = record.get(7).trim().isEmpty() ? null : record.get(7).trim();
                    if (record.size() >= 9) rollNumber = record.get(8).trim().isEmpty() ? null : record.get(8).trim();

                    return new CreateUserRequest(
                            record.get(0).trim(),
                            record.get(1).trim(),
                            Role.valueOf(record.get(2).trim().toUpperCase()),
                            record.get(3).trim(),
                            year, branch, division, batch, rollNumber
                    );
                },
                (CreateUserRequest request) -> {
                    // Process row using our existing validation/creation logic
                    // CSV rows don't pass through @Valid, so apply the same DTO constraints here
                    Set<ConstraintViolation<CreateUserRequest>> violations = validator.validate(request);
                    if (!violations.isEmpty()) {
                        return violations.stream()
                                .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                                .reduce((a, b) -> a + "; " + b)
                                .orElse("Invalid row");
                    }
                    try {
                        createUser(request);
                        return null; // success
                    } catch (DuplicateResourceException e) {
                        return e.getMessage();
                    } catch (Exception e) {
                        return e.getMessage();
                    }
                }
        );
    }

    // --- Helper Methods ---

    /**
     * An admin may not demote or deactivate themselves, and the last active admin
     * may not be removed: either would lock everyone out of user management.
     */
    private void guardAdminRemoval(User target, boolean staysActiveAdmin) {
        if (target.getRole() != Role.ADMIN || !target.isActive() || staysActiveAdmin) {
            return;
        }
        if (target.getId().equals(getCurrentAuthenticatedUser().getId())) {
            throw new InvalidStateException("You cannot deactivate, demote or delete your own admin account");
        }
        if (userRepository.countByRoleAndIsActiveTrue(Role.ADMIN) <= 1) {
            throw new InvalidStateException("At least one active admin must remain");
        }
    }

    private User getCurrentAuthenticatedUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();

        if (auth == null || auth.getName() == null) {
            throw new UnauthorizedException("No authenticated user found in context");
        }

        String email = auth.getName();
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new UnauthorizedException("Authenticated user not found in database"));
    }

    private UserSummaryResponse mapToSummary(User user) {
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