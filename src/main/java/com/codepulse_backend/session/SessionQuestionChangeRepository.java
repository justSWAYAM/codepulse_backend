package com.codepulse_backend.session;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SessionQuestionChangeRepository extends JpaRepository<SessionQuestionChange, UUID> {

    List<SessionQuestionChange> findAllBySessionIdOrderByCreatedAtAsc(UUID sessionId);

    long countBySessionId(UUID sessionId);
}

