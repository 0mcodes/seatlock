package com.omcodes.seatlock.booking;

import com.omcodes.seatlock.TestcontainersConfiguration;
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

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "seatlock.hold.ttl=PT10M")
@Import({TestcontainersConfiguration.class, TestClockConfig.class})
class HoldExpiryServiceTest {

    private static final Instant START = Instant.parse("2027-01-01T10:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(10);

    @Autowired private HoldExpiryService expiryService;
    @Autowired private HoldService holdService;
    @Autowired private VenueRepository venueRepository;
    @Autowired private VenueSeatRepository venueSeatRepository;
    @Autowired private EventRepository eventRepository;
    @Autowired private EventSeatRepository eventSeatRepository;
    @Autowired private SeatHoldRepository seatHoldRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private MutableClock clock;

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

    private void insertHold(Long seatId, Long userId) {
        EventSeat seat = eventSeatRepository.findById(seatId).orElseThrow();
        seat.hold();
        EventSeat saved = eventSeatRepository.save(seat);
        User user = userRepository.findById(userId).orElseThrow();
        seatHoldRepository.save(new SeatHold(saved, user, clock.instant(), TTL));
    }

    @Test
    void releasesExpiredHoldsAndKeepsActiveOnes() {
        Fixture f = createEvent(2);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");
        Long seat0 = f.seatIds().get(0);
        Long seat1 = f.seatIds().get(1);

        holdService.holdSeats(priya, f.eventId(), List.of(seat0));
        clock.advance(Duration.ofMinutes(5));
        holdService.holdSeats(rahul, f.eventId(), List.of(seat1));
        clock.advance(Duration.ofMinutes(5));

        int released = expiryService.sweep();

        assertThat(released).isEqualTo(1);
        assertThat(statusOf(seat0)).isEqualTo(SeatStatus.AVAILABLE);
        assertThat(statusOf(seat1)).isEqualTo(SeatStatus.HELD);
        assertThat(seatHoldRepository.count()).isEqualTo(1);
    }

    @Test
    void nothingToSweep_returnsZero() {
        Fixture f = createEvent(1);
        Long priya = createUser("priya");
        holdService.holdSeats(priya, f.eventId(), f.seatIds());

        assertThat(expiryService.sweep()).isZero();
        assertThat(statusOf(f.seatIds().get(0))).isEqualTo(SeatStatus.HELD);
    }

    @Test
    void sweepingTwice_isHarmless() {
        Fixture f = createEvent(1);
        Long priya = createUser("priya");
        holdService.holdSeats(priya, f.eventId(), f.seatIds());
        clock.advance(TTL);

        assertThat(expiryService.sweep()).isEqualTo(1);
        assertThat(expiryService.sweep()).isZero();
        assertThat(statusOf(f.seatIds().get(0))).isEqualTo(SeatStatus.AVAILABLE);
    }

    @Test
    void releasedSeatCanBeHeldAgain() {
        Fixture f = createEvent(1);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");
        holdService.holdSeats(priya, f.eventId(), f.seatIds());
        clock.advance(TTL);
        expiryService.sweep();

        HoldResult result = holdService.holdSeats(rahul, f.eventId(), f.seatIds());

        assertThat(result.seats()).hasSize(1);
        assertThat(statusOf(f.seatIds().get(0))).isEqualTo(SeatStatus.HELD);
    }

    @Test
    void sweepsMoreThanOneBatch() {
        Fixture f = createEvent(120);
        Long bulkUser = createUser("bulk");
        for (Long seatId : f.seatIds()) {
            insertHold(seatId, bulkUser);
        }
        clock.advance(TTL);

        int released = expiryService.sweep();

        assertThat(released).isEqualTo(120);
        assertThat(seatHoldRepository.count()).isZero();
        assertThat(eventSeatRepository.countByEventIdAndStatus(f.eventId(), SeatStatus.AVAILABLE))
                .isEqualTo(120);
    }
}