CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TABLE layer (
    code text PRIMARY KEY,
    active_version_id uuid,
    revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0)
);

CREATE TABLE layer_version (
    id uuid PRIMARY KEY,
    layer_code text NOT NULL REFERENCES layer(code),
    status text NOT NULL CHECK (status IN ('PASSED', 'FAILED')),
    feature_count integer NOT NULL CHECK (feature_count >= 0),
    geojson jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (layer_code, id)
);

ALTER TABLE layer ADD CONSTRAINT layer_active_fk
    FOREIGN KEY (code, active_version_id) REFERENCES layer_version(layer_code, id);

CREATE INDEX layer_version_history_idx ON layer_version (layer_code, created_at DESC, id);

CREATE TABLE validation_issue (
    version_id uuid NOT NULL REFERENCES layer_version(id),
    position integer NOT NULL,
    feature_index integer NOT NULL,
    feature_id text,
    code text NOT NULL,
    message text NOT NULL,
    location geometry(Point, 4326),
    PRIMARY KEY (version_id, position)
);

CREATE TABLE publication_event (
    layer_code text NOT NULL REFERENCES layer(code),
    revision bigint NOT NULL CHECK (revision > 0),
    action text NOT NULL CHECK (action IN ('PUBLISH', 'ROLLBACK')),
    previous_version_id uuid,
    version_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (layer_code, revision),
    FOREIGN KEY (layer_code, version_id) REFERENCES layer_version(layer_code, id),
    FOREIGN KEY (layer_code, previous_version_id) REFERENCES layer_version(layer_code, id)
);

INSERT INTO layer (code) VALUES ('equipment-safety-zones');
