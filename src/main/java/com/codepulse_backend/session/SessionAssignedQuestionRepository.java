package com.codepulse_backend.session;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SessionAssignedQuestionRepository extends JpaRepository<SessionAssignedQuestion, UUID> {

    List<SessionAssignedQuestion> findAllBySessionIdOrderByAssignedOrderAsc(UUID sessionId);

    boolean existsBySessionIdAndQuestionId(UUID sessionId, UUID questionId);

    void deleteAllBySessionId(UUID sessionId);
}

