package com.omcodes.seatlock.booking;

import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.InvalidRequestException;
import com.omcodes.seatlock.common.exception.ResourceNotFoundException;
import com.omcodes.seatlock.common.exception.SeatUnavailableException;
import com.omcodes.seatlock.event.Event;
import com.omcodes.seatlock.event.EventRepository;
import com.omcodes.seatlock.event.EventSeat;
import com.omcodes.seatlock.event.EventSeatRepository;
import com.omcodes.seatlock.event.EventStatus;
import com.omcodes.seatlock.event.SeatStatus;
import com.omcodes.seatlock.user.User;
import com.omcodes.seatlock.user.UserRepository;
import io.micrometer.core.instrument.config.validate.Validated;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

@Service
public class HoldService {
    static final int MAX_SEATS_PER_EVENT = 4;
    private static final String UNIQUE_VIOLATION = "23505";


    private final EventRepository eventRepository;
    private final EventSeatRepository eventSeatRepository;
    private final SeatHoldRepository seatHoldRepository;
    private final UserRepository userRepository;
    private final Clock clock;
    private final Duration holdTtl;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnlyTx;

    public HoldService(EventRepository eventRepository,
                       EventSeatRepository eventSeatRepository,
                       SeatHoldRepository seatHoldRepository,
                       UserRepository userRepository,
                       PlatformTransactionManager transactionManager,
                       Clock clock,
                       @Value("${seatlock.hold.ttl:PT10M}") Duration holdTtl){
        this.eventRepository = eventRepository;
        this.eventSeatRepository = eventSeatRepository;
        this.seatHoldRepository = seatHoldRepository;
        this.userRepository = userRepository;
        this.clock = clock;
        this.holdTtl = holdTtl;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnlyTx = new TransactionTemplate(transactionManager);
        this.readOnlyTx.setReadOnly(true);

    }

    public HoldResult holdSeats(Long userId, Long eventId, List<Long> seatIds){
        validateSeatIds(seatIds);
        try {
            return tx.execute(status -> doHold(userId,eventId,seatIds));
        }catch (OptimisticLockingFailureException e){
            throw new SeatUnavailableException(currentlyUnavailable(eventId,seatIds));
        }catch (DataIntegrityViolationException e){
            if(isUniqueViolation(e)){
                throw new SeatUnavailableException(currentlyUnavailable(eventId,seatIds));
            }
            throw e;
        }
    }

    static void validateSeatIds(List<Long> seatIds){
        if(seatIds==null || seatIds.isEmpty()){
            throw new InvalidRequestException("At least one seat is required.");
        }
        if(seatIds.size()>MAX_SEATS_PER_EVENT){
            throw new InvalidRequestException("At most "+MAX_SEATS_PER_EVENT+" seats per request.");
        }
        if(seatIds.stream().anyMatch(Objects::isNull)){
            throw new InvalidRequestException("Seat ids must not be null.");
        }
        if(new HashSet<>(seatIds).size()!= seatIds.size()){
            throw new InvalidRequestException("Duplicate seat Ids.");
        }
    }

    static boolean isUniqueViolation(DataIntegrityViolationException e){
        Throwable root = NestedExceptionUtils.getMostSpecificCause(e);
        return root instanceof SQLException sql && UNIQUE_VIOLATION.equals(sql.getSQLState());
    }

    private List<Long> currentlyUnavailable(Long eventId, List<Long> seatIds){
        List<Long> unavailalbe = readOnlyTx.execute(status ->
                eventSeatRepository.findForEvent(eventId,seatIds).stream()
                        .filter(seat->!seat.isAvailable())
                        .map(EventSeat::getId)
                        .toList());

        return (unavailalbe==null || unavailalbe.isEmpty()) ?seatIds:unavailalbe;
    }

    private HoldResult doHold(Long userId, Long eventId, List<Long> seatIds){
        Instant now = clock.instant();

        Event event = eventRepository.findById(eventId).orElseThrow(()->new ResourceNotFoundException("Event "+eventId+"not found"));
        if(event.getStatus()!=EventStatus.ON_SALE){
            throw new ConflictException("Event is not for sale.");
        }

        User user = userRepository.findById(userId).orElseThrow(()->new ResourceNotFoundException("User "+userId+"not found"));

        List<EventSeat> seats = eventSeatRepository.findForEvent(eventId,seatIds);
        if(seats.size()!=seatIds.size()){
            throw new InvalidRequestException("One or more seats do not belong to this event.");
        }

        long activeHolds = seatHoldRepository.findByUserAndEvent(userId,eventId).stream().filter(hold->!hold.isExpired(now)).count();
        if(activeHolds + seats.size() > MAX_SEATS_PER_EVENT){
            throw new ConflictException("At most "+MAX_SEATS_PER_EVENT+" allowed");
        }

        reclaimExpiredHolds(seats,now);

        List<Long> unavailable = seats.stream()
                .filter(seat -> !seat.isAvailable())
                .map(EventSeat::getId)
                .toList();
        if (!unavailable.isEmpty()) {
            throw new SeatUnavailableException(unavailable);
        }
        List<SeatHold> holds = new ArrayList<>();
        for (EventSeat seat : seats) {
            seat.hold();
            holds.add(new SeatHold(seat, user, now, holdTtl));
        }
        seatHoldRepository.saveAllAndFlush(holds);

        List<HoldResult.HeldSeat> held = seats.stream()
                .map(seat -> new HoldResult.HeldSeat(
                        seat.getId(),
                        seat.getVenueSeat().getSection(),
                        seat.getVenueSeat().getRowLabel(),
                        seat.getVenueSeat().getSeatNumber(),
                        seat.getPrice()))
                .toList();
        return new HoldResult(eventId, held, now.plus(holdTtl));
    }

    private void reclaimExpiredHolds(List<EventSeat> seats,Instant now){
        List<Long> heldSeatIds = seats.stream()
                .filter(seat->seat.getStatus()==SeatStatus.HELD)
                .map(EventSeat::getId)
                .toList();

        if(heldSeatIds.isEmpty()){
            return;
        }
        List<SeatHold> expired = seatHoldRepository.findByEventSeatIdIn(heldSeatIds).stream()
                .filter(hold -> hold.isExpired(now))
                .toList();
        if(expired.isEmpty()){
            return;
        }
        expired.forEach(hold->hold.getEventSeat().release());
        seatHoldRepository.deleteAll(expired);
        seatHoldRepository.flush();
    }
}
