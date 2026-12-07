package com.omcodes.seatlock.event;

import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.InvalidRequestException;
import com.omcodes.seatlock.common.exception.ResourceNotFoundException;
import com.omcodes.seatlock.venue.Venue;
import com.omcodes.seatlock.venue.VenueRepository;
import com.omcodes.seatlock.venue.VenueSeatRepository;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

@Service
public class EventAdminService {

    private static final BigDecimal MAX_PRICE = new BigDecimal("99999999.99");

    private final EventRepository eventRepository;
    private final EventSeatRepository eventSeatRepository;
    private final VenueRepository venueRepository;
    private final VenueSeatRepository venueSeatRepository;
    private final Clock clock;
    private final TransactionTemplate tx;

    public EventAdminService(EventRepository eventRepository,
                             EventSeatRepository eventSeatRepository,
                             VenueRepository venueRepository,
                             VenueSeatRepository venueSeatRepository,
                             PlatformTransactionManager transactionManager,
                             Clock clock) {
        this.eventRepository = eventRepository;
        this.eventSeatRepository = eventSeatRepository;
        this.venueRepository = venueRepository;
        this.venueSeatRepository = venueSeatRepository;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public AdminEventResult createEvent(CreateEventCommand command){
        validate(command);
        return tx.execute(status -> doCreate(command));
    }

    public AdminEventResult publish(Long eventId){
        return changeStatus(eventId,Event::putOnSale);
    }

    public AdminEventResult cancel(Long eventId) {
        return changeStatus(eventId, Event::cancel);
    }

    private AdminEventResult changeStatus(Long eventId, Consumer<Event> change) {
        try {
            return tx.execute(status -> {
                Event event = eventRepository.findById(eventId)
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Event " + eventId + " not found"));

                change.accept(event);

                return new AdminEventResult(
                        event.getId(),
                        event.getVenue().getId(),
                        event.getTitle(),
                        event.getStartsAt(),
                        event.getStatus(),
                        eventSeatRepository.countByEventId(eventId));
            });
        } catch (OptimisticLockingFailureException e) {
            throw new ConflictException(
                    "The event was changed by someone else. Please retry.");
        }
    }
    private void validate(CreateEventCommand command) {
        if (command == null || command.venueId() == null) {
            throw new InvalidRequestException("Venue is required");
        }
        if (command.title() == null || command.title().isBlank() || command.title().length() > 200) {
            throw new InvalidRequestException("Title must be 1 to 200 characters");
        }
        if (command.category() != null && command.category().length() > 50) {
            throw new InvalidRequestException("Category must be at most 50 characters");
        }
        if (command.startsAt() == null || !command.startsAt().isAfter(clock.instant())) {
            throw new InvalidRequestException("Start time must be in the future");
        }
        if (command.tierPrices() == null || command.tierPrices().isEmpty()) {
            throw new InvalidRequestException("A price for each seat tier is required");
        }
        command.tierPrices().forEach((tier, price) -> {
            if (tier == null || tier.isBlank() || tier.length() > 20) {
                throw new InvalidRequestException("Tier names must be 1 to 20 characters");
            }
            if (price == null || price.signum() <= 0 || price.scale() > 2 || price.compareTo(MAX_PRICE) > 0) {
                throw new InvalidRequestException("Invalid price for tier " + tier);
            }
        });
    }

    private AdminEventResult doCreate(CreateEventCommand command) {
        Venue venue = venueRepository.findById(command.venueId())
                .orElseThrow(() -> new ResourceNotFoundException("Venue " + command.venueId() + " not found"));

        long venueSeatCount = venueSeatRepository.countByVenueId(venue.getId());
        if (venueSeatCount == 0) {
            throw new InvalidRequestException("Venue has no seats defined");
        }

        Set<String> venueTiers = new HashSet<>(venueSeatRepository.findDistinctTiersByVenueId(venue.getId()));
        Set<String> missing = new TreeSet<>(venueTiers);
        missing.removeAll(command.tierPrices().keySet());
        Set<String> unknown = new TreeSet<>(command.tierPrices().keySet());
        unknown.removeAll(venueTiers);
        if (!missing.isEmpty()) {
            throw new InvalidRequestException("Missing price for tiers: " + missing);
        }
        if (!unknown.isEmpty()) {
            throw new InvalidRequestException("Unknown tiers: " + unknown);
        }

        Event event = eventRepository.saveAndFlush(
                new Event(venue, command.title(), command.category(), command.startsAt()));
        Long eventId = event.getId();

        long inserted = 0;
        for (var entry : command.tierPrices().entrySet()) {
            inserted += eventSeatRepository.createForEvent(eventId, venue.getId(), entry.getKey(), entry.getValue());
        }
        if (inserted != venueSeatCount) {
            throw new IllegalStateException(
                    "Generated " + inserted + " seats but the venue has " + venueSeatCount);
        }

        return new AdminEventResult(eventId, venue.getId(), event.getTitle(), event.getStartsAt(),
                event.getStatus(), inserted);
    }

}