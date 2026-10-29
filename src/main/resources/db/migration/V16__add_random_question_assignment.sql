-- Migration V16: Add random question assignment support
ALTER TABLE contests
    ADD COLUMN randomize_questions BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN questions_per_candidate INT NULL;

CREATE TABLE session_assigned_questions (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by      UUID,
    updated_by      UUID,
    session_id      UUID NOT NULL REFERENCES assessment_sessions(id) ON DELETE CASCADE,
    question_id     UUID NOT NULL REFERENCES questions(id) ON DELETE CASCADE,
    assigned_order  INT NOT NULL DEFAULT 0,
    CONSTRAINT uq_session_question UNIQUE (session_id, question_id)
);

CREATE INDEX idx_saq_session_id ON session_assigned_questions (session_id);

