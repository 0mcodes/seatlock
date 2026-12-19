package com.omcodes.seatlock.booking;

import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.IdempotencyKeyReusedException;
import com.omcodes.seatlock.common.exception.InvalidRequestException;
import com.omcodes.seatlock.common.exception.ResourceNotFoundException;
import com.omcodes.seatlock.common.persistence.ConstraintViolations;
import com.omcodes.seatlock.event.*;
import com.omcodes.seatlock.user.User;
import com.omcodes.seatlock.user.UserRepository;
import com.omcodes.seatlock.waitlist.WaitlistEntry;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BookingService {

    private final EventRepository eventRepository;
    private final EventSeatRepository eventSeatRepository;
    private final SeatHoldRepository seatHoldRepository;
    private final BookingRepository bookingRepository;
    private final UserRepository userRepository;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnlyTx;
    private final WaitlistHandoff waitlistHandoff;

    public BookingService(EventRepository eventRepository,
                          EventSeatRepository eventSeatRepository,
                          SeatHoldRepository seatHoldRepository,
                          BookingRepository bookingRepository,
                          UserRepository userRepository,
                          WaitlistHandoff waitlistHandoff,
                          PlatformTransactionManager transactionManager,
                          Clock clock) {
        this.eventRepository = eventRepository;
        this.eventSeatRepository = eventSeatRepository;
        this.seatHoldRepository = seatHoldRepository;
        this.bookingRepository = bookingRepository;
        this.userRepository = userRepository;
        this.waitlistHandoff = waitlistHandoff;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnlyTx = new TransactionTemplate(transactionManager);
        this.readOnlyTx.setReadOnly(true);
    }

    public BookingResult confirm(Long userId, Long eventId, List<Long> seatIds, String idempotencyKey) {
        HoldService.validateSeatIds(seatIds);
        validateKey(idempotencyKey);
        try {
            return tx.execute(status -> doConfirm(userId, eventId, seatIds, idempotencyKey));
        } catch (OptimisticLockingFailureException e) {
            return replayOrConflict(userId, eventId, seatIds, idempotencyKey);
        } catch (DataIntegrityViolationException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                return replayOrConflict(userId, eventId, seatIds, idempotencyKey);
            }
            throw e;
        } catch (ConflictException e) {
            return replayOrThrow(userId, eventId, seatIds, idempotencyKey, e);
        }
    }

    private void validateKey(String key){
        if(key==null || key.isBlank() || key.length()>64){
            throw new InvalidRequestException("Idempotency-Key must be 1 to 64 characters");
        }
    }

    private BookingResult replayOrConflict(Long userId, Long eventId, List<Long> seatIds, String key) {
        return replayOrThrow(userId, eventId, seatIds, key,
                new ConflictException("Your seat holds changed while confirming. Check your holds and try again."));
    }

    private BookingResult replayOrThrow(Long userId, Long eventId, List<Long> seatIds,
                                        String key, RuntimeException failure) {
        BookingResult existing = readOnlyTx.execute(status ->
                bookingRepository.findByUserIdAndIdempotencyKey(userId, key)
                        .map(booking -> replay(booking, eventId, seatIds))
                        .orElse(null));
        if (existing != null) {
            return existing;
        }
        throw failure;
    }

    private BookingResult replay(Booking existing,Long eventId,List<Long> seatIds){
        Set<Long> existingSeatIds = existing.getItems().stream()
                .map(item -> item.getEventSeat().getId())
                .collect(Collectors.toSet());
        boolean sameRequest = existing.getEvent().getId().equals(eventId)
                && existingSeatIds.equals(new HashSet<>(seatIds));

        if(!sameRequest){
            throw new IdempotencyKeyReusedException();
        }
        return toResult(existing,true);
    }

    private BookingResult   doConfirm(Long userId, Long eventId, List<Long> seatIds, String key){
        Instant now = clock.instant();

        var existing = bookingRepository.findByUserIdAndIdempotencyKey(userId,key);
        if(existing.isPresent()){
            return replay(existing.get(),eventId,seatIds);
        }

        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new ResourceNotFoundException("Event " + eventId + " not found"));
        if (event.getStatus() != EventStatus.ON_SALE) {
            throw new ConflictException("Event is not on sale");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User " + userId + " not found"));

        List<EventSeat> seats = eventSeatRepository.findForEvent(eventId, seatIds);
        if (seats.size() != seatIds.size()) {
            throw new InvalidRequestException("One or more seats do not belong to this event");
        }

        Map<Long, SeatHold> holdsBySeat = seatHoldRepository.findByUserAndEvent(userId, eventId).stream()
                .collect(Collectors.toMap(hold -> hold.getEventSeat().getId(), hold -> hold));

        List<SeatHold> usedHolds = new ArrayList<>();
        for (EventSeat seat : seats) {
            SeatHold hold = holdsBySeat.get(seat.getId());
            if (hold == null) {
                throw new ConflictException("You do not hold seat " + seat.getId());
            }
            if (hold.isExpired(now)) {
                throw new ConflictException("Your hold on seat " + seat.getId() + " has expired");
            }
            usedHolds.add(hold);
        }

        Booking booking = new Booking(user, event, key, now);
        for (EventSeat seat : seats) {
            seat.book();
            booking.addItem(seat, seat.getPrice());
        }
        usedHolds.forEach(SeatHold::onConfirmed);
        seatHoldRepository.deleteAll(usedHolds);
        bookingRepository.saveAndFlush(booking);

        return toResult(booking, false);
    }

    private BookingResult toResult(Booking booking, boolean replayed) {
        List<Long> seatIds = booking.getItems().stream()
                .map(item -> item.getEventSeat().getId())
                .toList();
        return new BookingResult(booking.getId(), booking.getEvent().getId(), booking.getStatus(),
                booking.getTotalAmount(), seatIds, booking.getCreatedAt(), replayed);
    }

    public BookingResult cancel(Long userId, Long bookingId) {
        try {
            return tx.execute(status -> doCancel(userId, bookingId));
        } catch (OptimisticLockingFailureException e) {
            BookingResult current = readOnlyTx.execute(status ->
                    bookingRepository.findWithItemsById(bookingId)
                            .filter(booking -> booking.getStatus() == BookingStatus.CANCELLED)
                            .map(booking -> toResult(booking, false))
                            .orElse(null));
            if (current != null) {
                return current;
            }
            throw new ConflictException("The booking changed while cancelling. Please try again.");
        }
    }

    private BookingResult doCancel(Long userId, Long bookingId) {
        Booking booking = bookingRepository.findWithItemsById(bookingId)
                .filter(found -> found.getUser().getId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Booking " + bookingId + " not found"));

        if (booking.getStatus() == BookingStatus.CANCELLED) {
            return toResult(booking, false);
        }

        List<Long> seatIds = booking.getItems().stream()
                .map(item -> item.getEventSeat().getId())
                .toList();
        List<EventSeat> seats = eventSeatRepository.findAllById(seatIds);

        booking.cancel();
        seats.forEach(EventSeat::release);
        bookingRepository.saveAndFlush(booking);

        Instant now = clock.instant();
        for (EventSeat seat : seats) {
            waitlistHandoff.offer(seat, now);
        }

        return toResult(booking, false);
    }

}