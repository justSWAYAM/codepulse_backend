-- Add proctoring fault tracking to assessment_sessions
ALTER TABLE assessment_sessions
    ADD COLUMN fault_count INT NOT NULL DEFAULT 0,
    ADD COLUMN violation_log TEXT;

