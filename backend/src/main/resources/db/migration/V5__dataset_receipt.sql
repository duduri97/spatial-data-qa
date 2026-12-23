-- One row for every time data arrived, or was supposed to: a file somebody uploaded, or one collecting run.
CREATE TABLE dataset_receipt (
    id uuid PRIMARY KEY,
    layer_code text NOT NULL REFERENCES layer(code),
    source text NOT NULL CHECK (source IN ('UPLOAD', 'COLLECT')),
    status text NOT NULL CHECK (status IN ('RUNNING', 'STORED', 'UNCHANGED', 'FAILED')),
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    row_count integer CHECK (row_count >= 0),
    duplicate_rows integer NOT NULL DEFAULT 0 CHECK (duplicate_rows >= 0),
    retries integer NOT NULL DEFAULT 0 CHECK (retries >= 0),
    content_hash text,
    failure text CHECK (failure IN ('TEMPORARY', 'BAD_DATA', 'INTERRUPTED', 'DAILY_LIMIT', 'NEEDS_FIX')),
    message text,
    version_id uuid,
    CHECK ((status = 'RUNNING') = (finished_at IS NULL)),
    CHECK ((status = 'FAILED') = (failure IS NOT NULL)),
    CHECK ((status = 'STORED') = (version_id IS NOT NULL)),
    FOREIGN KEY (layer_code, version_id) REFERENCES layer_version(layer_code, id)
);

-- Lets one run per layer start, however many servers there are. A database lock would do the same,
-- but it would hold a connection for as long as the API takes to answer.
CREATE UNIQUE INDEX dataset_receipt_one_run_idx ON dataset_receipt (layer_code) WHERE status = 'RUNNING';
CREATE INDEX dataset_receipt_history_idx ON dataset_receipt (layer_code, started_at DESC);

-- Until now every version came from a file. Repaired copies cannot be told apart, so they are counted as well.
INSERT INTO dataset_receipt (id, layer_code, source, status, started_at, finished_at, row_count, version_id)
SELECT gen_random_uuid(), layer_code, 'UPLOAD', 'STORED', created_at, created_at, feature_count, id
FROM layer_version;
