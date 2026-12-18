-- Watch progress (docs/architecture.md §4, §6.1c; decision 005). Keyed by a pseudonymous account id; nothing else
-- about the viewer is stored. A viewer's whole history is one DELETE.
CREATE TABLE progress (
    account_ref  TEXT             NOT NULL,
    title_id     TEXT             NOT NULL,
    position_sec DOUBLE PRECISION NOT NULL,
    duration_sec DOUBLE PRECISION NOT NULL,
    finished     BOOLEAN          NOT NULL,
    updated_at   TIMESTAMPTZ      NOT NULL,
    PRIMARY KEY (account_ref, title_id)
);
CREATE INDEX progress_recent ON progress (account_ref, updated_at DESC);
