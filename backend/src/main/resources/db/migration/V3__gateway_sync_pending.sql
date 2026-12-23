-- PENDING    : saved together with the publication, not sent yet
-- SUPERSEDED : a newer revision was delivered first, so this one no longer needs sending
ALTER TABLE gateway_sync_outbox
    DROP CONSTRAINT gateway_sync_outbox_status_check,
    DROP CONSTRAINT gateway_sync_outbox_attempts_check,
    ADD CONSTRAINT gateway_sync_outbox_status_check
        CHECK (status IN ('PENDING', 'SYNCED', 'SKIPPED_STANDALONE', 'COMPENSATED_PENDING_RETRY', 'SUPERSEDED')),
    ADD CONSTRAINT gateway_sync_outbox_attempts_check CHECK (attempts >= 0),
    ALTER COLUMN attempts SET DEFAULT 0;
