package com.omcodes.seatlock.common.exception;


public class ConflictException extends RuntimeException{
    public ConflictException(String message){
        super(message);
    }
}
