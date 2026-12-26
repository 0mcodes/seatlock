package com.omcodes.seatlock.auth;

public record TokenResponse(String accessToken, String tokenType, long expiresIn) {
}
