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
}
