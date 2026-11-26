package com.omcodes.seatlock.booking;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record HoldResult(Long eventId, List<HeldSeat> seats, Instant expiresAt) {
    public record HeldSeat(Long seatId,String section,String row,int number,BigDecimal price){

    }
}
