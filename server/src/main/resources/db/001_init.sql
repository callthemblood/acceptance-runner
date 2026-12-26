CREATE TABLE projects (
    id BIGINT PRIMARY KEY,
    name TEXT NOT NULL,
    config_path TEXT NOT NULL UNIQUE,
    approved_commands TEXT
);
CREATE TABLE runs (
    id BIGINT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    status TEXT NOT NULL,
    reason TEXT,
    tests_folder TEXT NOT NULL,
    environment TEXT,
    selection TEXT NOT NULL,
    stages TEXT NOT NULL,
    commits TEXT,
    created_at BIGINT NOT NULL,
    finished_at BIGINT
);
CREATE INDEX runs_by_project ON runs (project_id, id);
CREATE TABLE run_refs (
    run_id BIGINT NOT NULL REFERENCES runs (id),
    folder TEXT NOT NULL,
    branch TEXT NOT NULL,
    sha TEXT,
    PRIMARY KEY (run_id, folder)
);
CREATE TABLE results (
    run_id BIGINT NOT NULL REFERENCES runs (id),
    position INTEGER NOT NULL,
    name TEXT NOT NULL,
    status TEXT NOT NULL,
    seconds DOUBLE PRECISION NOT NULL,
    cause TEXT,
    details TEXT,
    attachments TEXT NOT NULL,
    label TEXT,
    PRIMARY KEY (run_id, position)
);
