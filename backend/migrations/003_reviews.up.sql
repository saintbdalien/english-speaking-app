
CREATE TABLE flashcards (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    learner uuid NOT NULL REFERENCES learners ON DELETE CASCADE,
    source_correction_id uuid NOT NULL UNIQUE,
    normalized_key bytea NOT NULL CHECK(octet_length(normalized_key) = 32),
    front text NOT NULL,
    back text NOT NULL,
    explanation text NOT NULL,
    due_at timestamptz NOT NULL DEFAULT now(),
    version integer NOT NULL DEFAULT 1 CHECK (version > 0),
    state text NOT NULL DEFAULT 'active' CHECK (state IN ('active', 'dismissed')),
    stage integer NOT NULL DEFAULT 0 CHECK (stage >= 0),
    scheduler_version integer NOT NULL DEFAULT 1 CHECK (scheduler_version > 0),
    UNIQUE (learner, normalized_key),
    UNIQUE (learner, id)
);
CREATE INDEX flashcards_due ON flashcards(learner,due_at,id) WHERE state='active';

CREATE TABLE reviews (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    learner uuid NOT NULL,
    card_id uuid NOT NULL,
    attempt_id uuid NOT NULL,
    grade text NOT NULL CHECK(grade IN ('again','hard','good','easy')),
    reviewed_at timestamptz NOT NULL,
    prior_version integer NOT NULL CHECK (prior_version > 0),
    prior_stage integer NOT NULL CHECK (prior_stage >= 0),
    next_stage integer NOT NULL CHECK (next_stage >= 0),
    prior_due_at timestamptz NOT NULL,
    next_due_at timestamptz NOT NULL CHECK (next_due_at > reviewed_at),
    scheduler_version integer NOT NULL CHECK (scheduler_version > 0),
    FOREIGN KEY(learner,card_id) REFERENCES flashcards(learner,id) ON DELETE CASCADE,
    UNIQUE (learner, attempt_id),
    UNIQUE (learner, card_id, prior_version)
);
