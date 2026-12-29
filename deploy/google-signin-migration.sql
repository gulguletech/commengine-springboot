-- Run ONCE on the database before deploying Google sign-in.
-- (Hibernate "update" adds new columns but never removes NOT NULL.)
ALTER TABLE users ALTER COLUMN phone DROP NOT NULL;
