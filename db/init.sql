BEGIN;

CREATE TABLE api_client (
    client_id varchar(32) PRIMARY KEY,
    key_hash varchar(64) NOT NULL UNIQUE
        CHECK (key_hash ~ '^[0-9a-f]{64}$'),
    request_limit integer NOT NULL CHECK (request_limit BETWEEN 1 AND 1000000),
    window_start timestamptz NOT NULL DEFAULT 'epoch',
    admitted integer NOT NULL DEFAULT 0
        CHECK (admitted >= 0 AND admitted <= request_limit),
    CHECK (window_start = date_trunc('minute', window_start))
);

-- Hashes avoid storing the actual credential. These published keys are only for learning.
INSERT INTO api_client (client_id, key_hash, request_limit) VALUES
('alice', encode(sha256(convert_to('demo-key-a', 'UTF8')), 'hex'), 5),
('bob', encode(sha256(convert_to('demo-key-b', 'UTF8')), 'hex'), 5);

COMMIT;
