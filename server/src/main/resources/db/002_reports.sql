ALTER TABLE runs ADD COLUMN exit_code INTEGER;
ALTER TABLE runs ADD COLUMN expected_tests INTEGER;
ALTER TABLE runs ADD COLUMN origin TEXT;
ALTER TABLE results ADD COLUMN kind TEXT;
CREATE TABLE evidence (
    run_id BIGINT NOT NULL REFERENCES runs (id),
    name TEXT NOT NULL,
    data TEXT NOT NULL,
    PRIMARY KEY (run_id, name)
);
CREATE TABLE coverage (
    project_id BIGINT PRIMARY KEY,
    data TEXT NOT NULL
);
CREATE TABLE preset_starts (
    project_id BIGINT NOT NULL,
    preset TEXT NOT NULL,
    started_at BIGINT NOT NULL,
    PRIMARY KEY (project_id, preset)
);
