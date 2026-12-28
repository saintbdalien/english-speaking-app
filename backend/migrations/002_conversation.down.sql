ALTER TABLE jobs DROP CONSTRAINT jobs_turn_fk;
DELETE FROM jobs USING turns WHERE jobs.turn_id=turns.id;
DROP TABLE turns, uploads, sessions, receipts, learners;
