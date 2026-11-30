package com.omcodes.seatlock.booking;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record BookingResult (Long bookingId,
                             Long eventId,
                             BookingStatus status,
                             BigDecimal totalAmount,
                             List<Long> seatIds,
                             Instant createdAt,
                             boolean replayed){
}
