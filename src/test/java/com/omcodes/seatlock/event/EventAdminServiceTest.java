package com.omcodes.seatlock.event;

import com.omcodes.seatlock.TestcontainersConfiguration;
import com.omcodes.seatlock.booking.BookingRepository;
import com.omcodes.seatlock.booking.HoldResult;
import com.omcodes.seatlock.booking.HoldService;
import com.omcodes.seatlock.booking.SeatHoldRepository;
import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.InvalidRequestException;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "seatlock.hold.ttl=PT10M")
@Import({TestcontainersConfiguration.class, TestClockConfig.class})
class EventAdminServiceTest {

    private static final Instant START = Instant.parse("2027-01-01T10:00:00Z");
    private static final Instant EVENT_START = START.plus(Duration.ofDays(30));

    @Autowired private EventAdminService eventAdminService;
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

    private Long createVenue(int standardSeats, int vipSeats) {
        Venue venue = venueRepository.save(new Venue("Test Arena", "Mumbai", "1 Test Road"));
        List<VenueSeat> seats = new ArrayList<>();
        for (int i = 1; i <= standardSeats; i++) {
            seats.add(new VenueSeat(venue, "A", "1", i, "STANDARD"));
        }
        for (int i = 1; i <= vipSeats; i++) {
            seats.add(new VenueSeat(venue, "V", "1", i, "VIP"));
        }
        venueSeatRepository.saveAll(seats);
        return venue.getId();
    }

    private CreateEventCommand command(Long venueId, Map<String, BigDecimal> prices) {
        return new CreateEventCommand(venueId, "Test Concert", "MUSIC", EVENT_START, prices);
    }

    private Map<String, BigDecimal> standardAndVip() {
        return Map.of("STANDARD", new BigDecimal("500.00"), "VIP", new BigDecimal("1500.00"));
    }

    private Long createUser(String name) {
        return userRepository.save(new User(name + "@test.com", "hash", Role.ATTENDEE, clock.instant())).getId();
    }

    @Test
    void createsOneSeatPerVenueSeatPricedByTier() {
        Long venueId = createVenue(3, 2);

        AdminEventResult result = eventAdminService.createEvent(command(venueId, standardAndVip()));

        assertThat(result.status()).isEqualTo(EventStatus.DRAFT);
        assertThat(result.seatCount()).isEqualTo(5);
        List<EventSeat> seats = eventSeatRepository.findAll();
        assertThat(seats).hasSize(5);
        assertThat(seats).allSatisfy(seat -> {
            assertThat(seat.getStatus()).isEqualTo(SeatStatus.AVAILABLE);
            assertThat(seat.getVersion()).isEqualTo(0L);
        });
        BigDecimal total = seats.stream().map(EventSeat::getPrice).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(total).isEqualByComparingTo("4500.00");
    }

    @Test
    void missingTierPrice_isRejected_andNothingIsSaved() {
        Long venueId = createVenue(3, 2);

        assertThatThrownBy(() -> eventAdminService.createEvent(
                command(venueId, Map.of("STANDARD", new BigDecimal("500.00")))))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("VIP");

        assertThat(eventRepository.count()).isZero();
        assertThat(eventSeatRepository.count()).isZero();
    }

    @Test
    void unknownTier_isRejected() {
        Long venueId = createVenue(3, 0);

        assertThatThrownBy(() -> eventAdminService.createEvent(command(venueId, standardAndVip())))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("VIP");

        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void venueWithoutSeats_isRejected() {
        Long venueId = createVenue(0, 0);

        assertThatThrownBy(() -> eventAdminService.createEvent(command(venueId, standardAndVip())))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("no seats");
    }

    @Test
    void startInThePast_isRejected() {
        Long venueId = createVenue(1, 0);
        CreateEventCommand past = new CreateEventCommand(venueId, "Old Show", "MUSIC",
                START.minusSeconds(1), Map.of("STANDARD", new BigDecimal("500.00")));

        assertThatThrownBy(() -> eventAdminService.createEvent(past))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("future");
    }

    @Test
    void invalidPrices_areRejected() {
        Long venueId = createVenue(1, 0);

        assertThatThrownBy(() -> eventAdminService.createEvent(
                command(venueId, Map.of("STANDARD", BigDecimal.ZERO))))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> eventAdminService.createEvent(
                command(venueId, Map.of("STANDARD", new BigDecimal("500.123")))))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void draftEventIsNotHoldable_untilPublished() {
        Long venueId = createVenue(1, 0);
        AdminEventResult created = eventAdminService.createEvent(
                command(venueId, Map.of("STANDARD", new BigDecimal("500.00"))));
        Long seatId = eventSeatRepository.findAll().get(0).getId();
        Long priya = createUser("priya");

        assertThatThrownBy(() -> holdService.holdSeats(priya, created.eventId(), List.of(seatId)))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("Event is not for sale");

        AdminEventResult published = eventAdminService.publish(created.eventId());
        HoldResult hold = holdService.holdSeats(priya, created.eventId(), List.of(seatId));

        assertThat(published.status()).isEqualTo(EventStatus.ON_SALE);
        assertThat(hold.seats()).hasSize(1);
    }

    @Test
    void publishTwice_isAConflict() {
        Long venueId = createVenue(1, 0);
        AdminEventResult created = eventAdminService.createEvent(
                command(venueId, Map.of("STANDARD", new BigDecimal("500.00"))));
        eventAdminService.publish(created.eventId());

        assertThatThrownBy(() -> eventAdminService.publish(created.eventId()))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void cancelledEventCannotBePublished() {
        Long venueId = createVenue(1, 0);
        AdminEventResult created = eventAdminService.createEvent(
                command(venueId, Map.of("STANDARD", new BigDecimal("500.00"))));

        AdminEventResult cancelled = eventAdminService.cancel(created.eventId());

        assertThat(cancelled.status()).isEqualTo(EventStatus.CANCELLED);
        assertThatThrownBy(() -> eventAdminService.publish(created.eventId()))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void generatesSeatsForALargeVenueInOneGo() {
        Long venueId = createVenue(1000, 0);

        AdminEventResult result = eventAdminService.createEvent(
                command(venueId, Map.of("STANDARD", new BigDecimal("300.00"))));

        assertThat(result.seatCount()).isEqualTo(1000);
        assertThat(eventSeatRepository.countByEventIdAndStatus(result.eventId(), SeatStatus.AVAILABLE))
                .isEqualTo(1000);
    }
}