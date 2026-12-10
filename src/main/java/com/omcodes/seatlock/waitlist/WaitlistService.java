package com.omcodes.seatlock.waitlist;

import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.ResourceNotFoundException;
import com.omcodes.seatlock.common.persistence.ConstraintViolations;
import com.omcodes.seatlock.event.Event;
import com.omcodes.seatlock.event.EventRepository;
import com.omcodes.seatlock.event.EventSeatRepository;
import com.omcodes.seatlock.event.EventStatus;
import com.omcodes.seatlock.event.SeatStatus;
import com.omcodes.seatlock.user.User;
import com.omcodes.seatlock.user.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class WaitlistService {

    private static final List<WaitlistStatus> ACTIVE = List.of(WaitlistStatus.WAITING,WaitlistStatus.NOTIFIED);

    private final WaitlistEntryRepository waitlistEntryRepository;
    private final EventRepository eventRepository;
    private final EventSeatRepository eventSeatRepository;
    private final UserRepository userRepository;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnlyTx;

    public WaitlistService(WaitlistEntryRepository waitlistEntryRepository,
                           EventRepository eventRepository,
                           EventSeatRepository eventSeatRepository,
                           UserRepository userRepository,
                           PlatformTransactionManager transactionManager,
                           Clock clock) {
        this.waitlistEntryRepository = waitlistEntryRepository;
        this.eventRepository = eventRepository;
        this.eventSeatRepository = eventSeatRepository;
        this.userRepository = userRepository;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnlyTx = new TransactionTemplate(transactionManager);
        this.readOnlyTx.setReadOnly(true);
    }

    public WaitlistResult join(Long userId, Long eventId) {
        try {
            return tx.execute(status -> doJoin(userId, eventId));
        } catch (DataIntegrityViolationException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                WaitlistResult existing = readOnlyTx.execute(status ->
                        findActive(userId, eventId).map(entry -> toResult(entry, false)).orElse(null));
                if (existing != null) {
                    return existing;
                }
            }
            throw e;
        }
    }


    public void leave(Long userId, Long eventId) {

        try {
            tx.executeWithoutResult(status -> {
                WaitlistEntry entry = findActive(userId, eventId)
                        .orElseThrow(() -> new ResourceNotFoundException("You are not on thus list."));
                if (entry.getStatus() != WaitlistStatus.WAITING){
                    throw new ConflictException(
                            "A seat is reserved for you from the playlist.Confirm or let it go.");
                }
                waitlistEntryRepository.delete(entry);
                waitlistEntryRepository.flush();
            });
        } catch (DataIntegrityViolationException e) {
            throw new ConflictException("Your waitlist status just changed please try again.");
        }
    }

    private WaitlistResult doJoin(Long userId, Long eventId){
        Instant now = clock.instant();

        Event event = eventRepository.findById(eventId)
                .orElseThrow(()->
                        new ResourceNotFoundException("Event "+ eventId + "not found"));
        if (event.getStatus() != EventStatus.ON_SALE) {
            throw new ConflictException("Event is not on sale");
        }

        Optional<WaitlistEntry> existing = findActive(userId,eventId);
        if(existing.isPresent()){
            return toResult(existing.get(),false);
        }
        if (eventSeatRepository.countByEventIdAndStatus(
                eventId, SeatStatus.AVAILABLE) > 0) {
            throw new ConflictException(
                    "Seats are still available. Hold them instead of joining the waitlist.");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() ->
                        new ResourceNotFoundException("User " + userId + " not found"));
        WaitlistEntry entry =
                waitlistEntryRepository.saveAndFlush(
                        new WaitlistEntry(event, user, now));
        return toResult(entry, true);
    }

    private Optional<WaitlistEntry> findActive(Long userId, Long eventId) {
        return waitlistEntryRepository.findByEventIdAndUserIdAndStatusIn(eventId, userId, ACTIVE);
    }

    private WaitlistResult toResult(WaitlistEntry entry, boolean created) {
        long position = 0;
        if (entry.getStatus() == WaitlistStatus.WAITING) {
            position = waitlistEntryRepository.countAhead(
                    entry.getEvent().getId(), WaitlistStatus.WAITING, entry.getCreatedAt(), entry.getId()) + 1;
        }
        return new WaitlistResult(entry.getId(), entry.getEvent().getId(), entry.getStatus(), position, created);
    }

}
