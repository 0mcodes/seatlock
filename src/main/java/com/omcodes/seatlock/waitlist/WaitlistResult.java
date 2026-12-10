package com.omcodes.seatlock.waitlist;

public record WaitlistResult(Long entryId, Long eventId, WaitlistStatus status, long position, boolean created) {
}
