package com.omcodes.seatlock.booking;

import com.omcodes.seatlock.common.persistence.ConstraintViolations;
import com.omcodes.seatlock.event.EventSeat;
import com.omcodes.seatlock.event.EventSeatRepository;
import com.omcodes.seatlock.event.SeatStatus;
import com.omcodes.seatlock.waitlist.WaitlistEntryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

@Service
public class HoldExpiryService {

    private static final Logger log = LoggerFactory.getLogger(HoldExpiryService.class);
    private static final int BATCH_SIZE = 100;

    private final SeatHoldRepository seatHoldRepository;
    private final EventSeatRepository eventSeatRepository;
    private final WaitlistEntryRepository waitlistEntryRepository;
    private final WaitlistHandoff waitlistHandoff;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnlyTx;

    public HoldExpiryService(SeatHoldRepository seatHoldRepository,
                             EventSeatRepository eventSeatRepository,
                             WaitlistEntryRepository waitlistEntryRepository,
                             WaitlistHandoff waitlistHandoff,
                             PlatformTransactionManager transactionManager,
                             Clock clock) {
        this.seatHoldRepository = seatHoldRepository;
        this.eventSeatRepository = eventSeatRepository;
        this.waitlistEntryRepository = waitlistEntryRepository;
        this.waitlistHandoff = waitlistHandoff;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnlyTx = new TransactionTemplate(transactionManager);
        this.readOnlyTx.setReadOnly(true);
    }

    public int sweep() {
        int total = 0;
        while (true) {
            Instant now = clock.instant();
            List<Long> holdIds = readOnlyTx.execute(status ->
                    seatHoldRepository.findTop100ByExpiresAtLessThanEqualOrderByExpiresAtAsc(now).stream()
                            .map(SeatHold::getId)
                            .toList());
            if (holdIds == null || holdIds.isEmpty()) {
                return total;
            }

            int releasedInBatch = 0;
            for (Long holdId : holdIds) {
                if (releaseIfExpired(holdId, now)) {
                    releasedInBatch++;
                }
            }
            total += releasedInBatch;

            if (releasedInBatch == 0 || holdIds.size() < BATCH_SIZE) {
                return total;
            }
        }
    }

    public int reconcileWaitlists() {
        List<Long> seatIds = readOnlyTx.execute(status ->
                waitlistEntryRepository.findFreeSeatIdsForWaitingEvents(PageRequest.of(0, BATCH_SIZE)));
        if (seatIds == null || seatIds.isEmpty()) {
            return 0;
        }
        int handedOff = 0;
        for (Long seatId : seatIds) {
            if (offerFreeSeat(seatId)) {
                handedOff++;
            }
        }
        return handedOff;
    }

    private boolean releaseIfExpired(Long holdId, Instant now) {
        try {
            Boolean released = tx.execute(status -> {
                SeatHold hold = seatHoldRepository.findById(holdId).orElse(null);
                if (hold == null || !hold.isExpired(now)) {
                    return false;
                }
                EventSeat seat = hold.getEventSeat();
                hold.onExpired();
                if (seat.getStatus() == SeatStatus.HELD) {
                    seat.release();
                }
                seatHoldRepository.delete(hold);
                seatHoldRepository.flush();
                waitlistHandoff.offer(seat, clock.instant());
                return true;
            });
            return Boolean.TRUE.equals(released);
        } catch (ConcurrencyFailureException e) {
            log.debug("Hold {} changed during the sweep, leaving it for the next run", holdId);
            return false;
        }
    }

    private boolean offerFreeSeat(Long seatId) {
        try {
            Boolean offered = tx.execute(status -> {
                EventSeat seat = eventSeatRepository.findById(seatId).orElse(null);
                return seat != null && waitlistHandoff.offer(seat, clock.instant());
            });
            return Boolean.TRUE.equals(offered);
        } catch (ConcurrencyFailureException e) {
            log.debug("Seat {} changed during reconciliation, leaving it for the next run", seatId);
            return false;
        } catch (DataIntegrityViolationException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                log.debug("Seat {} was taken during reconciliation", seatId);
                return false;
            }
            throw e;
        }
    }
}