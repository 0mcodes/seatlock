package com.omcodes.seatlock.common.web;

import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.IdempotencyKeyReusedException;
import com.omcodes.seatlock.common.exception.InvalidRequestException;
import com.omcodes.seatlock.common.exception.ResourceNotFoundException;
import com.omcodes.seatlock.common.exception.SeatUnavailableException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/test-errors")
public class ErrorProbeController {

    public record Body(@NotBlank String name) {
    }

    @GetMapping("/not-found")
    public void notFound() {
        throw new ResourceNotFoundException("Thing 7 not found");
    }

    @GetMapping("/invalid")
    public void invalid() {
        throw new InvalidRequestException("At most 4 seats per request");
    }

    @GetMapping("/seat-unavailable")
    public void seatUnavailable() {
        throw new SeatUnavailableException(List.of(5L, 9L));
    }

    @GetMapping("/conflict")
    public void conflict() {
        throw new ConflictException("Event is not on sale");
    }

    @GetMapping("/key-reused")
    public void keyReused() {
        throw new IdempotencyKeyReusedException();
    }

    @GetMapping("/lock")
    public void lock() {
        throw new OptimisticLockingFailureException("stale row");
    }

    @GetMapping("/boom")
    public void boom() {
        throw new IllegalStateException("secret internals: table seat_holds");
    }

    @PostMapping("/validate")
    public void validate(@Valid @RequestBody Body body) {
    }
}