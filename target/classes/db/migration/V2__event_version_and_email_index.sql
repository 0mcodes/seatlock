ALTER TABLE events ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

CREATE UNIQUE INDEX uq_users_email_lower ON users (lower(email));