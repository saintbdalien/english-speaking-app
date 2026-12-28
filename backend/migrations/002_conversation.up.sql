CREATE TABLE learners (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    token_hash bytea UNIQUE NOT NULL CHECK(octet_length(token_hash)=32),
    media_key bytea NOT NULL DEFAULT (uuid_send(gen_random_uuid()) || uuid_send(gen_random_uuid())),
    valid_until timestamptz NOT NULL DEFAULT now() + interval '1 hour',
    timezone text NOT NULL DEFAULT 'UTC',
    policy_version text,
    accepted boolean NOT NULL DEFAULT false,
    optional_analytics boolean NOT NULL DEFAULT false,
    accepted_at timestamptz
);

CREATE TABLE receipts (
    learner uuid NOT NULL REFERENCES learners ON DELETE CASCADE,
    operation text NOT NULL,
    key uuid NOT NULL,
    fingerprint bytea NOT NULL,
    resource uuid NOT NULL,
    receipt jsonb,
    PRIMARY KEY (learner,operation,key)
);

CREATE TABLE sessions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    learner uuid NOT NULL REFERENCES learners ON DELETE CASCADE,
    client_session_id uuid NOT NULL,
    mode text NOT NULL,
    topic text NOT NULL,
    started_at timestamptz NOT NULL DEFAULT now(),
    ended_at timestamptz,
    UNIQUE (learner,client_session_id),
    UNIQUE (learner,id)
);
CREATE INDEX session_history ON sessions(learner,started_at,id);

CREATE TABLE uploads (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    learner uuid NOT NULL REFERENCES learners ON DELETE CASCADE,
    size_bytes integer NOT NULL CHECK(size_bytes BETWEEN 76 AND 1920044),
    expires_at timestamptz NOT NULL DEFAULT now() + interval '1 hour',
    payload bytea,
    voiced_ms integer,
    UNIQUE (learner,id)
);
CREATE INDEX upload_expiry ON uploads(expires_at);

CREATE TABLE turns (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    learner uuid NOT NULL REFERENCES learners ON DELETE CASCADE,
    session_id uuid NOT NULL,
    client_turn_id uuid NOT NULL,
    upload_id uuid UNIQUE,
    request_tts boolean NOT NULL,
    status text NOT NULL DEFAULT 'queued' CHECK(status IN ('queued','processing','completed','cancelled','failed')),
    phase text CHECK(phase IN ('stt','llm','tts','commit')),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    transcript text,
    reply jsonb,
    voiced_ms integer NOT NULL DEFAULT 0,
    result jsonb,
    error jsonb,
    playback bytea,
    playback_until timestamptz,
    FOREIGN KEY(learner,session_id) REFERENCES sessions(learner,id) ON DELETE CASCADE,
    FOREIGN KEY(learner,upload_id) REFERENCES uploads(learner,id),
    UNIQUE (learner,client_turn_id),
    CHECK ((status = 'completed') = (result IS NOT NULL)),
    CHECK ((status = 'failed') = (error IS NOT NULL)),
    CHECK ((status = 'processing') = (phase IS NOT NULL))
);
CREATE UNIQUE INDEX one_open_turn ON turns(session_id) WHERE status IN ('queued','processing');
CREATE INDEX turn_history ON turns(session_id,created_at,id);
CREATE INDEX daily_usage ON turns(learner,updated_at,status);
CREATE INDEX playback_expiry ON turns(playback_until) WHERE playback IS NOT NULL;
ALTER TABLE jobs ADD CONSTRAINT jobs_turn_fk FOREIGN KEY (turn_id) REFERENCES turns ON DELETE CASCADE;
