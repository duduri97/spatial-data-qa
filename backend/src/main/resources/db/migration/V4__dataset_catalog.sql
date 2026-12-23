-- Topics only help people find a dataset. They grow over time, so they live in a table (two levels at most).
CREATE TABLE dataset_topic (
    code text PRIMARY KEY,
    name text NOT NULL,
    parent_code text REFERENCES dataset_topic(code),
    CHECK (parent_code IS DISTINCT FROM code)
);

-- change_mode, cadence and role decide how the code treats the data, so their values are fixed here.
-- change_mode has one value for now: every upload replaces the whole layer.
-- A dataset with an empty classification can be uploaded and checked, but not published.
CREATE TABLE dataset (
    code text PRIMARY KEY,
    name text NOT NULL,
    topic_code text REFERENCES dataset_topic(code),
    change_mode text CHECK (change_mode IN ('FULL')),
    cadence text CHECK (cadence IN ('DAILY', 'WEEKLY', 'MONTHLY', 'ON_DEMAND')),
    role text CHECK (role IN ('REFERENCE', 'SUPPORTING', 'DERIVED'))
);

INSERT INTO dataset_topic (code, name, parent_code) VALUES
    ('facility', '시설', NULL),
    ('safety', '안전', NULL),
    ('equipment', '설비', 'facility'),
    ('pipe', '관로', 'facility'),
    ('safety-zone', '안전구역', 'safety');

INSERT INTO dataset (code, name, topic_code, change_mode, cadence, role) VALUES
    ('safety-zones', '설비 안전구역', 'safety-zone', 'FULL', 'MONTHLY', 'REFERENCE'),
    ('equipment', '설비 위치', 'equipment', 'FULL', 'DAILY', 'REFERENCE'),
    ('underground-pipes', '지하 관로', 'pipe', 'FULL', 'MONTHLY', 'SUPPORTING');

ALTER TABLE layer
    ADD COLUMN name text,
    ADD COLUMN dataset_code text REFERENCES dataset(code),
    ADD COLUMN geometry_kind text CHECK (geometry_kind IN ('POINT', 'LINE', 'POLYGON'));

UPDATE layer SET name = '설비 안전구역', dataset_code = 'safety-zones', geometry_kind = 'POLYGON'
WHERE code = 'equipment-safety-zones';

INSERT INTO layer (code, name, dataset_code, geometry_kind) VALUES
    ('equipment-points', '설비 위치', 'equipment', 'POINT'),
    ('underground-pipe-lines', '지하 관로', 'underground-pipes', 'LINE');

ALTER TABLE layer
    ALTER COLUMN name SET NOT NULL,
    ALTER COLUMN dataset_code SET NOT NULL,
    ALTER COLUMN geometry_kind SET NOT NULL;

CREATE INDEX layer_dataset_idx ON layer (dataset_code);

-- One row means "run this check on this kind of data". Up to allowed_percent of the features may have the problem:
-- within it the problem is a warning, above it (or always, when it is 0) the version cannot be published.
-- Format, ID and coordinate checks are not listed because they always block.
CREATE TABLE check_rule (
    code text NOT NULL,
    geometry_kind text NOT NULL CHECK (geometry_kind IN ('POINT', 'LINE', 'POLYGON')),
    role text NOT NULL CHECK (role IN ('REFERENCE', 'SUPPORTING', 'DERIVED')),
    allowed_percent integer NOT NULL CHECK (allowed_percent BETWEEN 0 AND 100),
    PRIMARY KEY (geometry_kind, role, code)
);

INSERT INTO check_rule (code, geometry_kind, role, allowed_percent) VALUES
    ('REQUIRED_NAME', 'POINT', 'REFERENCE', 0),
    ('REQUIRED_NAME', 'POINT', 'SUPPORTING', 20),
    ('REQUIRED_NAME', 'POINT', 'DERIVED', 20),
    ('REQUIRED_NAME', 'LINE', 'REFERENCE', 0),
    ('REQUIRED_NAME', 'LINE', 'SUPPORTING', 20),
    ('REQUIRED_NAME', 'LINE', 'DERIVED', 20),
    ('REQUIRED_NAME', 'POLYGON', 'REFERENCE', 0),
    ('REQUIRED_NAME', 'POLYGON', 'SUPPORTING', 20),
    ('REQUIRED_NAME', 'POLYGON', 'DERIVED', 20),
    ('DUPLICATE_LOCATION', 'POINT', 'REFERENCE', 0),
    ('DUPLICATE_LOCATION', 'POINT', 'SUPPORTING', 10),
    ('DUPLICATE_LOCATION', 'POINT', 'DERIVED', 10),
    ('ZERO_LENGTH_LINE', 'LINE', 'REFERENCE', 0),
    ('ZERO_LENGTH_LINE', 'LINE', 'SUPPORTING', 10),
    ('ZERO_LENGTH_LINE', 'LINE', 'DERIVED', 0),
    ('INVALID_GEOMETRY', 'POLYGON', 'REFERENCE', 0),
    ('INVALID_GEOMETRY', 'POLYGON', 'SUPPORTING', 0),
    ('INVALID_GEOMETRY', 'POLYGON', 'DERIVED', 0),
    ('POLYGON_OVERLAP', 'POLYGON', 'REFERENCE', 0),
    ('POLYGON_OVERLAP', 'POLYGON', 'SUPPORTING', 10),
    ('POLYGON_OVERLAP', 'POLYGON', 'DERIVED', 0);

-- Every problem found so far made its version fail.
ALTER TABLE validation_issue
    ADD COLUMN severity text NOT NULL DEFAULT 'BLOCK' CHECK (severity IN ('BLOCK', 'WARN'));
ALTER TABLE validation_issue ALTER COLUMN severity DROP DEFAULT;
