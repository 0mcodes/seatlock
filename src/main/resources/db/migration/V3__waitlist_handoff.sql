-- A user may queue again after an earlier entry finished.
ALTER TABLE waitlist_entries DROP CONSTRAINT IF EXISTS uq_waitlist_event_user;
CREATE UNIQUE INDEX uq_waitlist_active_event_user
    ON waitlist_entries (event_id, user_id)
    WHERE status IN ('WAITING', 'NOTIFIED');

-- New terminal state for entries that ended in a booking.
ALTER TABLE waitlist_entries DROP CONSTRAINT IF EXISTS waitlist_entries_status_check;
ALTER TABLE waitlist_entries
    ADD CONSTRAINT waitlist_entries_status_check
    CHECK (status IN ('WAITING', 'NOTIFIED', 'EXPIRED', 'FULFILLED'));

-- Remember which waitlist entry earned a hold.
ALTER TABLE seat_holds
    ADD COLUMN waitlist_entry_id BIGINT REFERENCES waitlist_entries (id);
CREATE INDEX idx_seat_holds_waitlist_entry ON seat_holds (waitlist_entry_id);