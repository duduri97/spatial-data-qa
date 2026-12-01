CREATE TABLE gateway_sync_outbox (
    layer_code text NOT NULL REFERENCES layer(code),
    revision bigint NOT NULL,
    version_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('SYNCED', 'SKIPPED_STANDALONE', 'COMPENSATED_PENDING_RETRY')),
    attempts integer NOT NULL DEFAULT 1 CHECK (attempts >= 1),
    last_error text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (layer_code, revision),
    FOREIGN KEY (layer_code, revision) REFERENCES publication_event(layer_code, revision)
);
