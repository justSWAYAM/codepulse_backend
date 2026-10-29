package com.codepulse_backend.question.service;

import com.codepulse_backend.common.enums.Role;
import com.codepulse_backend.common.exception.DuplicateResourceException;
import com.codepulse_backend.common.exception.ResourceNotFoundException;
import com.codepulse_backend.question.dto.CreateSubjectRequest;
import com.codepulse_backend.question.dto.SubjectResponse;
import com.codepulse_backend.question.entity.Question;
import com.codepulse_backend.question.entity.Subject;
import com.codepulse_backend.question.repository.QuestionRepository;
import com.codepulse_backend.question.repository.SubjectRepository;
import com.codepulse_backend.user.User;
import com.codepulse_backend.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Manages subject folders in the global question library.
 * Subjects are a simple, globally shared flat list — no nesting.
 * Name uniqueness is enforced case-insensitively.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubjectService {

    private final SubjectRepository subjectRepository;
    private final QuestionRepository questionRepository;
    private final UserRepository userRepository;

    // ─── List ─────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<SubjectResponse> getAllSubjects() {
        return subjectRepository.findAll()
                .stream()
                .map(this::toResponse)
                .toList();
    }

    // ─── Create ───────────────────────────────────────────────────────────────

    @Transactional
    public SubjectResponse createSubject(CreateSubjectRequest request) {
        String trimmedName = request.name().trim();

        if (subjectRepository.existsByNameIgnoreCase(trimmedName)) {
            throw new DuplicateResourceException(
                    "A subject with the name '" + trimmedName + "' already exists");
        }

        User currentUser = getCurrentUser();

        Subject subject = Subject.builder()
                .name(trimmedName)
                .createdBy(currentUser.getId())
                .build();

        Subject saved = subjectRepository.save(subject);
        log.info("Subject '{}' created by {} (id: {})", saved.getName(),
                currentUser.getEmail(), saved.getId());

        return toResponse(saved);
    }

    // ─── Delete ───────────────────────────────────────────────────────────────

    @Transactional
    public void deleteSubject(UUID id) {
        Subject subject = getSubjectEntityById(id);
        User currentUser = getCurrentUser();

        boolean isAdmin = currentUser.getRole() == Role.ADMIN;
        boolean isCreator = subject.getCreatedBy() != null && subject.getCreatedBy().equals(currentUser.getId());

        if (!isAdmin && !isCreator) {
            throw new AccessDeniedException("Only the creator or an Admin can delete this subject folder");
        }

        // Detach all questions from this subject so they remain in the library as unfiled questions
        questionRepository.detachSubjectFromQuestions(id);

        subjectRepository.delete(subject);
        log.info("Subject folder '{}' (id: {}) deleted by {}", subject.getName(), id, currentUser.getEmail());
    }

    // ─── Add / Assign Questions to Subject ───────────────────────────────────

    @Transactional
    public void addQuestionsToSubject(UUID subjectId, List<UUID> questionIds) {
        Subject subject = getSubjectEntityById(subjectId);
        User currentUser = getCurrentUser();

        boolean isAdmin = currentUser.getRole() == Role.ADMIN;
        boolean isCreator = subject.getCreatedBy() != null && subject.getCreatedBy().equals(currentUser.getId());

        if (!isAdmin && !isCreator) {
            throw new AccessDeniedException("Only the folder creator or an Admin can add questions to this folder");
        }

        List<Question> questions = questionRepository.findAllById(questionIds);
        for (Question q : questions) {
            if (q.getContestId() != null) {
                throw new IllegalArgumentException("Contest questions cannot be filed into the question library");
            }
            q.setSubject(subject);
        }

        questionRepository.saveAll(questions);
        log.info("{} question(s) assigned to subject folder '{}' by {}", questions.size(), subject.getName(), currentUser.getEmail());
    }

    // ─── Get by ID (used internally by library service) ──────────────────────

    @Transactional(readOnly = true)
    public Subject getSubjectEntityById(UUID id) {
        return subjectRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Subject not found with id: " + id));
    }

    // ─── Mapper ───────────────────────────────────────────────────────────────

    private SubjectResponse toResponse(Subject s) {
        return new SubjectResponse(s.getId(), s.getName(), s.getCreatedBy(), s.getCreatedAt());
    }

    // ─── Helper ───────────────────────────────────────────────────────────────

    private User getCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return userRepository.findByEmail(auth.getName())
                .orElseThrow(() -> new ResourceNotFoundException("Authenticated user not found"));
    }
}
