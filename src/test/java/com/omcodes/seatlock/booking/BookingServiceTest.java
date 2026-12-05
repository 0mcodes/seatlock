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

    @Test
    void confirmsBookingFromHolds(){
        Fixture f = createEvent(3);
        Long brajesh = createUser("brajesh");
        List<Long> seats = f.seatIds().subList(0,2);
        holdService.holdSeats(brajesh,f.eventId(),seats);

        BookingResult result = bookingService.confirm(brajesh, f.eventId(), seats, "key-1");

        assertThat(result.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(result.replayed()).isFalse();
        assertThat(result.totalAmount()).isEqualByComparingTo("1000.00");
        assertThat(result.seatIds()).containsExactlyInAnyOrderElementsOf(seats);
        assertThat(statusOf(seats.get(0))).isEqualTo(SeatStatus.BOOKED);
        assertThat(statusOf(seats.get(1))).isEqualTo(SeatStatus.BOOKED);
        assertThat(statusOf(f.seatIds().get(2))).isEqualTo(SeatStatus.AVAILABLE);
        assertThat(seatHoldRepository.count()).isZero();
        assertThat(bookingRepository.count()).isEqualTo(1);
    }

    @Test
    void retryWithSameKeyReturnsOriginalBooking() {
        Fixture f = createEvent(2);
        Long priya = createUser("priya");
        List<Long> seats = f.seatIds();
        holdService.holdSeats(priya, f.eventId(), seats);

        BookingResult first = bookingService.confirm(priya, f.eventId(), seats, "key-1");
        BookingResult second = bookingService.confirm(priya, f.eventId(), seats, "key-1");

        assertThat(second.replayed()).isTrue();
        assertThat(second.bookingId()).isEqualTo(first.bookingId());
        assertThat(bookingRepository.count()).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentSeats_isRejected() {
        Fixture f = createEvent(2);
        Long priya = createUser("priya");
        Long seat0 = f.seatIds().get(0);
        Long seat1 = f.seatIds().get(1);
        holdService.holdSeats(priya, f.eventId(), List.of(seat0, seat1));
        bookingService.confirm(priya, f.eventId(), List.of(seat0), "key-1");

        assertThatThrownBy(() -> bookingService.confirm(priya, f.eventId(), List.of(seat1), "key-1"))
                .isInstanceOf(IdempotencyKeyReusedException.class);

        assertThat(statusOf(seat1)).isEqualTo(SeatStatus.HELD);
        assertThat(bookingRepository.count()).isEqualTo(1);
    }

    @Test
    void sameKeyFromDifferentUsers_isAllowed() {
        Fixture f = createEvent(2);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");
        Long seat0 = f.seatIds().get(0);
        Long seat1 = f.seatIds().get(1);
        holdService.holdSeats(priya, f.eventId(), List.of(seat0));
        holdService.holdSeats(rahul, f.eventId(), List.of(seat1));

        BookingResult a = bookingService.confirm(priya, f.eventId(), List.of(seat0), "same-key");
        BookingResult b = bookingService.confirm(rahul, f.eventId(), List.of(seat1), "same-key");

        assertThat(a.replayed()).isFalse();
        assertThat(b.replayed()).isFalse();
        assertThat(a.bookingId()).isNotEqualTo(b.bookingId());
        assertThat(bookingRepository.count()).isEqualTo(2);
    }

    @Test
    void expiredHold_cannotBeConfirmed() {
        Fixture f = createEvent(1);
        Long priya = createUser("priya");
        Long seat = f.seatIds().get(0);
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        clock.advance(TTL);

        assertThatThrownBy(() -> bookingService.confirm(priya, f.eventId(), List.of(seat), "key-1"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("expired");

        assertThat(bookingRepository.count()).isZero();
        assertThat(statusOf(seat)).isEqualTo(SeatStatus.HELD);
    }

    @Test
    void someoneElseHold_cannotBeConfirmed(){
        Fixture f = createEvent(1);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");
        Long seat = f.seatIds().get(0);
        holdService.holdSeats(priya,f.eventId(),List.of(seat));

        assertThatThrownBy(()->bookingService.confirm(rahul,f.eventId(),List.of(seat),"key-r"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("do not hold");

        assertThat(statusOf(seat)).isEqualTo(SeatStatus.HELD);
        assertThat(bookingRepository.count()).isZero();
    }

    @Test
    void cancelFreesSeatForResale() {
        Fixture f = createEvent(1);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");
        Long seat = f.seatIds().get(0);
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        BookingResult first = bookingService.confirm(priya, f.eventId(), List.of(seat), "key-p");

        BookingResult cancelled = bookingService.cancel(priya, first.bookingId());

        assertThat(cancelled.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(statusOf(seat)).isEqualTo(SeatStatus.AVAILABLE);

        holdService.holdSeats(rahul, f.eventId(), List.of(seat));
        BookingResult second = bookingService.confirm(rahul, f.eventId(), List.of(seat), "key-r");

        assertThat(second.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(statusOf(seat)).isEqualTo(SeatStatus.BOOKED);
        assertThat(activeItems(first.bookingId())).isZero();
        assertThat(activeItems(second.bookingId())).isEqualTo(1);
    }

    @Test
    void cancellingTwice_doesNotTouchSeatNowHeldBySomeoneElse() {
        Fixture f = createEvent(1);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");
        Long seat = f.seatIds().get(0);
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        BookingResult booking = bookingService.confirm(priya, f.eventId(), List.of(seat), "key-p");
        bookingService.cancel(priya, booking.bookingId());
        holdService.holdSeats(rahul, f.eventId(), List.of(seat));

        BookingResult again = bookingService.cancel(priya, booking.bookingId());

        assertThat(again.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(again.bookingId()).isEqualTo(booking.bookingId());
        assertThat(statusOf(seat)).isEqualTo(SeatStatus.HELD);
        assertThat(seatHoldRepository.count()).isEqualTo(1);
    }

    @Test
    void cannotCancelAnotherUsersBooking() {
        Fixture f = createEvent(1);
        Long priya = createUser("priya");
        Long rahul = createUser("rahul");
        Long seat = f.seatIds().get(0);
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        BookingResult booking = bookingService.confirm(priya, f.eventId(), List.of(seat), "key-p");

        assertThatThrownBy(() -> bookingService.cancel(rahul, booking.bookingId()))
                .isInstanceOf(ResourceNotFoundException.class);

        assertThat(bookingRepository.findById(booking.bookingId()).orElseThrow().getStatus())
                .isEqualTo(BookingStatus.CONFIRMED);
        assertThat(statusOf(seat)).isEqualTo(SeatStatus.BOOKED);
    }


}