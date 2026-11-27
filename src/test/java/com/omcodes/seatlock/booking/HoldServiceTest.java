package com.omcodes.seatlock.booking;

import com.omcodes.seatlock.TestcontainersConfiguration;
import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.SeatUnavailableException;
import com.omcodes.seatlock.event.Event;
import com.omcodes.seatlock.event.EventRepository;
import com.omcodes.seatlock.event.EventSeat;
import com.omcodes.seatlock.event.EventSeatRepository;
import com.omcodes.seatlock.event.SeatStatus;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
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
@Import(TestcontainersConfiguration.class)
class HoldServiceTest {

    private static final Instant START = Instant.parse("2027-01-01T10:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(10);
    private static final int USERS = 10;

    @Autowired
    private HoldService holdService;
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
    private UserRepository userRepository;
    @Autowired
    private MutableClock clock;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetClock() {
        clock.set(START);
    }

    @AfterEach
    void cleanUp() {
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
        Venue venue = venueRepository.save(new Venue("Test Arena", "Mumbai", "Test Road 45"));
        Event event = new Event(venue, "Test Concert", "Music", Instant.parse("2027-06-01T18:00:00Z"));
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
        User user = new User(name + " @test.com", "hash", Role.ATTENDEE, clock.instant());
        return userRepository.save(user).getId();
    }

    private SeatStatus statusOf(Long seatId) {
        return eventSeatRepository.findById(seatId).orElseThrow().getStatus();
    }

    @Test
    void holdsTwoSeats() {
        Fixture f = createEvent(3);
        Long userId = createUser("Randeep");

        HoldResult result = holdService.holdSeats(
                userId, f.eventId(), List.of(f.seatIds().get(0), f.seatIds().get(1)));

        assertThat(result.seats()).hasSize(2);
        assertThat(result.expiresAt()).isEqualTo(START.plus(TTL));
        assertThat(statusOf(f.seatIds().get(0))).isEqualTo(SeatStatus.HELD);
        assertThat(statusOf(f.seatIds().get(1))).isEqualTo(SeatStatus.HELD);
        assertThat(statusOf(f.seatIds().get(2))).isEqualTo(SeatStatus.AVAILABLE);
        assertThat(seatHoldRepository.count()).isEqualTo(2);

    }

    @Test
    void oneSeatTaken_noSeatIdsHeld() {
        Fixture f = createEvent(3);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");
        Long seat1 = f.seatIds().get(0);
        Long seat2 = f.seatIds().get(1);

        holdService.holdSeats(priya, f.eventId(), List.of(seat2));

        assertThatThrownBy(() -> holdService.holdSeats(rahul, f.eventId(), List.of(seat1, seat2)))
                .isInstanceOfSatisfying(SeatUnavailableException.class,
                        e -> assertThat(e.getSeatIds()).containsExactly(seat2));

        assertThat(statusOf(seat1)).isEqualTo(SeatStatus.AVAILABLE);
        assertThat(seatHoldRepository.count()).isEqualTo(1);

    }

    @Test
    void tenUsersRaceForOneSeat_exactlyOneHoldSucceeds() throws Exception {
        Fixture f = createEvent(1);
        Long seatId = f.seatIds().get(0);
        List<Long> userIds = new ArrayList<>();
        for (int i = 0; i < USERS; i++) {
            userIds.add(createUser("racer" + i));
        }

        CountDownLatch ready = new CountDownLatch(USERS);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(USERS);
        int wins = 0;
        int conflicts = 0;

        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (Long userId : userIds) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        holdService.holdSeats(userId, f.eventId(), List.of(seatId));
                        return true;
                    } catch (SeatUnavailableException e) {
                        return false;
                    }
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            for (Future<Boolean> result : results) {
                if (result.get(15, TimeUnit.SECONDS)) {
                    wins++;
                } else {
                    conflicts++;
                }
            }
        } finally {
            go.countDown();
            pool.shutdownNow();
        }

        assertThat(wins).isEqualTo(1);
        assertThat(conflicts).isEqualTo(USERS - 1);
        assertThat(seatHoldRepository.count()).isEqualTo(1);
        assertThat(statusOf(seatId)).isEqualTo(SeatStatus.HELD);
    }

    @Test
    void holdExpiredAtExactExpiryInstant_canBeTakenOver(){
        Fixture f = createEvent(1);
        Long seatId = f.seatIds().get(0);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");

        holdService.holdSeats(priya,f.eventId(),List.of(seatId));
        clock.advance(TTL);

        HoldResult result = holdService.holdSeats(rahul,f.eventId(),List.of(seatId));
        assertThat(result.seats()).hasSize(1);
        assertThat(statusOf(seatId)).isEqualTo(SeatStatus.HELD);
        assertThat(seatHoldRepository.count()).isEqualTo(1);

        Long holderId = new TransactionTemplate(transactionManager)
                .execute(status -> seatHoldRepository.findAll().get(0).getUser().getId());
        assertThat(holderId).isEqualTo(rahul);
    }

    @Test
    void holdStillActiveOneSecondBeforeExpiry_seatIsUnavailable(){
        Fixture f = createEvent(1);
        Long seatId = f.seatIds().get(0);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");

        holdService.holdSeats(priya,f.eventId(),List.of(seatId));
        clock.advance(TTL.minusSeconds(1));

        assertThatThrownBy(()->holdService.holdSeats(rahul,f.eventId(),List.of(seatId)))
                .isInstanceOf(SeatUnavailableException.class);
        assertThat(seatHoldRepository.count()).isEqualTo(1);
    }

    @Test
    void userCannotHoldMoreThanFourSeatsPerEvent() {
        Fixture f = createEvent(6);
        Long userId = createUser("priya");
        List<Long> seats = f.seatIds();

        holdService.holdSeats(userId, f.eventId(), seats.subList(0, 3));

        assertThatThrownBy(() -> holdService.holdSeats(userId, f.eventId(), seats.subList(3, 5)))
                .isInstanceOf(ConflictException.class)
                .isNotInstanceOf(SeatUnavailableException.class);
        assertThat(statusOf(seats.get(3))).isEqualTo(SeatStatus.AVAILABLE);

        holdService.holdSeats(userId, f.eventId(), seats.subList(3, 4));
        assertThat(seatHoldRepository.count()).isEqualTo(4);
    }
    @TestConfiguration
    static class TestClockConfig {

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(START);
        }
    }

    static class MutableClock extends Clock {

        private volatile Instant current;

        MutableClock(Instant start) {
            this.current = start;
        }

        void set(Instant instant) {
            this.current = instant;
        }

        void advance(Duration duration) {
            this.current = current.plus(duration);
        }

        @Override
        public Instant instant() {
            return current;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}

