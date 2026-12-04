package com.omcodes.seatlock.booking;

import com.omcodes.seatlock.TestcontainersConfiguration;
import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.IdempotencyKeyReusedException;
import com.omcodes.seatlock.common.exception.ResourceNotFoundException;
import com.omcodes.seatlock.event.Event;
import com.omcodes.seatlock.event.EventRepository;
import com.omcodes.seatlock.event.EventSeat;
import com.omcodes.seatlock.event.EventSeatRepository;
import com.omcodes.seatlock.event.SeatStatus;
import com.omcodes.seatlock.support.MutableClock;
import com.omcodes.seatlock.support.TestClockConfig;
import com.omcodes.seatlock.user.Role;
import com.omcodes.seatlock.user.User;
import com.omcodes.seatlock.user.UserRepository;
import com.omcodes.seatlock.venue.Venue;
import com.omcodes.seatlock.venue.VenueRepository;
import com.omcodes.seatlock.venue.VenueSeat;
import com.omcodes.seatlock.venue.VenueSeatRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "seatlock.hold.ttl=PT10M")
@Import({TestcontainersConfiguration.class, TestClockConfig.class})
class BookingServiceTest {

    private static final Instant START = Instant.parse("2027-01-01T10:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(10);
    private static final int USERS = 10;

    @Autowired
    private HoldService holdService;
    @Autowired
    private BookingService bookingService;
    @Autowired
    private VenueRepository venueRepository;
    @Autowired
    private VenueSeatRepository venueSeatRepository;
    @Autowired
    private EventRepository eventRepository;
    @Autowired
    private EventSeatRepository eventSeatRepository;
    @Autowired
    private SeatHoldRepository seatHoldRepository;
    @Autowired
    private BookingRepository bookingRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private MutableClock clock;

    @BeforeEach
    void resetClock() {
        clock.set(START);
    }

    @AfterEach
    void cleanUp() {
        bookingRepository.deleteAll();
        seatHoldRepository.deleteAll();
        eventSeatRepository.deleteAll();
        eventRepository.deleteAll();
        venueSeatRepository.deleteAll();
        venueRepository.deleteAll();
        userRepository.deleteAll();
    }

    private record Fixture(Long eventId, List<Long> seatIds) {
    }

    private Fixture createEvent(int seatCount) {
        Venue venue = venueRepository.save(new Venue("Test Arena", "Mumbai", "1 Test Road"));
        Event event = new Event(venue, "Test Concert", "MUSIC", Instant.parse("2027-06-01T18:00:00Z"));
        event.putOnSale();
        event = eventRepository.save(event);

        List<Long> seatIds = new ArrayList<>();
        for (int i = 1; i <= seatCount; i++) {
            VenueSeat venueSeat = venueSeatRepository.save(new VenueSeat(venue, "A", "1", i, "STANDARD"));
            EventSeat seat = eventSeatRepository.save(new EventSeat(event, venueSeat, new BigDecimal("500.00")));
            seatIds.add(seat.getId());
        }
        return new Fixture(event.getId(), seatIds);
    }

    private Long createUser(String name) {
        return userRepository.save(new User(name + "@test.com", "hash", Role.ATTENDEE, clock.instant())).getId();
    }

    private SeatStatus statusOf(Long seatId) {
        return eventSeatRepository.findById(seatId).orElseThrow().getStatus();
    }

    private long activeItems(Long bookingId) {
        Booking booking = bookingRepository.findWithItemsById(bookingId).orElseThrow();
        return booking.getItems().stream()
                .filter(item -> item.getStatus() == BookingItemStatus.ACTIVE)
                .count();
    }
}