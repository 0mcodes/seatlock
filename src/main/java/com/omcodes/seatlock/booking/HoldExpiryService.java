package com.omcodes.seatlock.booking;

import com.omcodes.seatlock.event.EventSeat;
import com.omcodes.seatlock.event.SeatStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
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
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnlyTx;
    private final WaitlistHandoff waitlistHandoff;

    public HoldExpiryService(SeatHoldRepository seatHoldRepository,
                             PlatformTransactionManager transactionManager,
                             Clock clock,
                             WaitlistHandoff waitListHandoff){
        this.seatHoldRepository = seatHoldRepository;
        this.clock = clock;
        this.waitlistHandoff = waitListHandoff;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnlyTx = new TransactionTemplate(transactionManager);
        this.readOnlyTx.setReadOnly(true);
    }

    public int sweep(){
        int total = 0;
        while(true){
            Instant now = clock.instant();
            List<Long> holdIds = readOnlyTx.execute(status ->
                    seatHoldRepository.findTop100ByExpiresAtLessThanEqualOrderByExpiresAtAsc(now).stream())
                    .map(SeatHold::getId)
                    .toList();
            if(holdIds==null || holdIds.isEmpty()){
                return total;
            }

            int releasedInBatch = 0;
            for(Long holdId:holdIds){
                if(releaseIfExpired(holdId,now)){
                    releasedInBatch++;
                }
            }
            total+=releasedInBatch;

            if(releasedInBatch==0 || holdIds.size()<BATCH_SIZE){
                return total;
            }
        }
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
        } catch (OptimisticLockingFailureException e) {
            log.debug("Hold {} changed during the sweep, leaving it for the next run", holdId);
            return false;
        }
    }
}
