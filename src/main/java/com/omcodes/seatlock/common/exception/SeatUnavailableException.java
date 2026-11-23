package com.omcodes.seatlock.common.exception;

import java.util.List;

public class SeatUnavailableException extends ConflictException{
    private final List<Long> seatIds;

    public SeatUnavailableException(List<Long> seatIds){
        super("One or more requested seats were just taken.");
        this.seatIds = List.copyOf(seatIds);
    }

    public List<Long> getSeatIds(){
        return seatIds;
    }
}
