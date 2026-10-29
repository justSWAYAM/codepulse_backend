-- Migration V17: Live question change and score penalty support

ALTER TABLE assessment_sessions
    ADD COLUMN question_change_count INT NOT NULL DEFAULT 0,
    ADD COLUMN question_change_penalty NUMERIC(10,2) NOT NULL DEFAULT 0;

ALTER TABLE results
    ADD COLUMN penalty_score NUMERIC(10,2) NOT NULL DEFAULT 0,
    ADD COLUMN question_change_count INT NOT NULL DEFAULT 0;

ALTER TABLE submissions
    ADD COLUMN question_changed BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE session_question_changes (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by      UUID,
    updated_by      UUID,
    session_id      UUID NOT NULL REFERENCES assessment_sessions(id) ON DELETE CASCADE,
    old_question_id UUID NOT NULL REFERENCES questions(id) ON DELETE CASCADE,
    new_question_id UUID NOT NULL REFERENCES questions(id) ON DELETE CASCADE,
    changed_by      UUID NOT NULL REFERENCES users(id),
    penalty_applied NUMERIC(10,2) NOT NULL DEFAULT 5.00,
    reason          TEXT
);

CREATE INDEX idx_sqc_session_id ON session_question_changes (session_id);

