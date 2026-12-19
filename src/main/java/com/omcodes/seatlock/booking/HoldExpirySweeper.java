package com.omcodes.seatlock.booking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "seatlock.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class HoldExpirySweeper {

    private static final Logger log = LoggerFactory.getLogger(HoldExpirySweeper.class);

    private final HoldExpiryService holdExpiryService;

    public HoldExpirySweeper(HoldExpiryService holdExpiryService) {
        this.holdExpiryService = holdExpiryService;
    }

    @Scheduled(fixedDelayString = "${seatlock.hold.sweep-interval:PT30S}")
    public void run() {
        try {
            int released = holdExpiryService.sweep();
            int handedOff = holdExpiryService.reconcileWaitlists();
            if (released > 0 || handedOff>0) {
                log.info("Released {} expired seat holds, handed {} free seats to waitlist.", released);
            }
        } catch (RuntimeException e) {
            log.error("Hold expiry sweep failed", e);
        }
    }
}