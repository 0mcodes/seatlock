package com.omcodes.seatlock.event;

import java.time.Instant;

public record AdminEventResult(Long eventId,
                               Long venueId,
                               String title,
                               Instant startsAt,
                               EventStatus status,
                               long seatCount) {
}