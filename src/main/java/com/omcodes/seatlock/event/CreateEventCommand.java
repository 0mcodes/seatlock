package com.omcodes.seatlock.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

public record CreateEventCommand(Long venueId,
                                 String title,
                                 String category,
                                 Instant startsAt,
                                 Map<String, BigDecimal> tierPrices) {
}
