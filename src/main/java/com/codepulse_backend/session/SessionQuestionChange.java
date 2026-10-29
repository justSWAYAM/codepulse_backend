package com.codepulse_backend.session;

import com.codepulse_backend.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "session_question_changes")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SessionQuestionChange extends BaseEntity {

    @Column(name = "session_id", nullable = false)
    private UUID sessionId;

    @Column(name = "old_question_id", nullable = false)
    private UUID oldQuestionId;

    @Column(name = "new_question_id", nullable = false)
    private UUID newQuestionId;

    @Column(name = "changed_by", nullable = false)
    private UUID changedBy;

    @Column(name = "penalty_applied", nullable = false, precision = 10, scale = 2)
    private BigDecimal penaltyApplied;

    @Column(name = "reason")
    private String reason;
}

