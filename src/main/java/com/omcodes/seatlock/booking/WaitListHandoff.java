package com.omcodes.seatlock.booking;

import com.omcodes.seatlock.event.EventSeat;
import com.omcodes.seatlock.waitlist.WaitlistEntry;
import com.omcodes.seatlock.waitlist.WaitlistEntryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

@Component
public class WaitListHandoff {

    private static final Logger log = LoggerFactory.getLogger(WaitListHandoff.class);

    private final WaitlistEntryRepository waitlistEntryRepository;
    private final SeatHoldRepository seatHoldRepository;
    private final Duration holdTtl;

    public WaitlistHandoff(WaitlistEntryRepository waitlistEntryRepository,
                           SeatHoldRepository seatHoldRepository,
                           @Value("${seatlock.hold.ttl:PT10M}") Duration holdTtl) {
        this.waitlistEntryRepository = waitlistEntryRepository;
        this.seatHoldRepository = seatHoldRepository;
        this.holdTtl = holdTtl;
    }

    public boolean offer(EventSeat seat,Instant now){
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "offer() must run inside the transaction that freed the seat: the row lock lasts only until commit");
        }
        if (!seat.isAvailable()) {
            return false;
        }

        Optional<WaitlistEntry> next = waitlistEntryRepository.lockNextWaiting(seat.getEvent().getId());
        if (next.isEmpty()) {
            return false;
        }

        WaitlistEntry entry = next.get();
        entry.markNotified();
        seat.hold();
        seatHoldRepository.save(new SeatHold(seat, entry.getUser(), now, holdTtl, entry));
        log.info("Seat {} handed to waitlisted user {} until {}",
                seat.getId(), entry.getUser().getId(), now.plus(holdTtl));
        return true;
    }




}
