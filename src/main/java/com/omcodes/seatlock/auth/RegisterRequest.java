package com.omcodes.seatlock.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;

public record RegisterRequest(@NotBlank @Email @Size(max=225) String email,
                              @NotBlank @Size(min = 8,max = 72) String password) {

    @Override
    public String toString(){
        return "RegisterRequest[email=" + email + ", password=***]";
    }
}
