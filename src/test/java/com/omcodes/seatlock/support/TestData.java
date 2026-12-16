package com.omcodes.seatlock.support;

import com.omcodes.seatlock.booking.BookingRepository;
import com.omcodes.seatlock.booking.SeatHoldRepository;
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
import com.omcodes.seatlock.waitlist.WaitlistEntry;
import com.omcodes.seatlock.waitlist.WaitlistEntryRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Component
public class TestData {

    public record Fixture(Long eventId, List<Long> seatIds) {
    }

    private final VenueRepository venueRepository;
    private final VenueSeatRepository venueSeatRepository;
    private final EventRepository eventRepository;
    private final EventSeatRepository eventSeatRepository;
    private final SeatHoldRepository seatHoldRepository;
    private final BookingRepository bookingRepository;
    private final WaitlistEntryRepository waitlistEntryRepository;
    private final UserRepository userRepository;
    private final Clock clock;

    public TestData(VenueRepository venueRepository,
                    VenueSeatRepository venueSeatRepository,
                    EventRepository eventRepository,
                    EventSeatRepository eventSeatRepository,
                    SeatHoldRepository seatHoldRepository,
                    BookingRepository bookingRepository,
                    WaitlistEntryRepository waitlistEntryRepository,
                    UserRepository userRepository,
                    Clock clock) {
        this.venueRepository = venueRepository;
        this.venueSeatRepository = venueSeatRepository;
        this.eventRepository = eventRepository;
        this.eventSeatRepository = eventSeatRepository;
        this.seatHoldRepository = seatHoldRepository;
        this.bookingRepository = bookingRepository;
        this.waitlistEntryRepository = waitlistEntryRepository;
        this.userRepository = userRepository;
        this.clock = clock;
    }

    public Fixture createEvent(int seatCount) {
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

    public Long createUser(String name) {
        return userRepository.save(new User(name + "@test.com", "hash", Role.ATTENDEE, clock.instant())).getId();
    }

    public WaitlistEntry enqueue(Long eventId, Long userId) {
        Event event = eventRepository.findById(eventId).orElseThrow();
        User user = userRepository.findById(userId).orElseThrow();
        return waitlistEntryRepository.saveAndFlush(new WaitlistEntry(event, user, clock.instant()));
    }

    public SeatStatus statusOf(Long seatId) {
        return eventSeatRepository.findById(seatId).orElseThrow().getStatus();
    }

    public void cleanUp() {
        bookingRepository.deleteAll();
        seatHoldRepository.deleteAll();
        waitlistEntryRepository.deleteAll();
        eventSeatRepository.deleteAll();
        eventRepository.deleteAll();
        venueSeatRepository.deleteAll();
        venueRepository.deleteAll();
        userRepository.deleteAll();
    }
}