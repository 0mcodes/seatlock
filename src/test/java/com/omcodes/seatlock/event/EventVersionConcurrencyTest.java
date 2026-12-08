
package com.omcodes.seatlock.event;

import com.omcodes.seatlock.TestcontainersConfiguration;
import com.omcodes.seatlock.booking.SeatHoldRepository;
import com.omcodes.seatlock.support.TestClockConfig;
import com.omcodes.seatlock.venue.Venue;
import com.omcodes.seatlock.venue.VenueRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "seatlock.hold.ttl=PT10M")
@Import({TestcontainersConfiguration.class, TestClockConfig.class})
class EventVersionConcurrencyTest {

    private static final int THREADS = 2;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private SeatHoldRepository seatHoldRepository;


    @Autowired
    private VenueRepository venueRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void twoTransactionsUpdateSameEvent_exactlyOneWins() throws Exception {

        // Create the event before starting concurrent transactions.
        Venue venue = venueRepository.save(
                new Venue("Test Arena", "Mumbai", "1 Test Road"));

        Event event = eventRepository.saveAndFlush(
                new Event(
                        venue,
                        "Original Concert",
                        "MUSIC",
                        Instant.parse("2027-06-01T18:00:00Z")
                )
        );

        Long eventId = event.getId();

        CyclicBarrier allLoaded = new CyclicBarrier(THREADS);

        TransactionTemplate tx =
                new TransactionTemplate(transactionManager);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);

        try {
            List<Future<Boolean>> results = new ArrayList<>();

            for (int i = 0; i < THREADS; i++) {
                final int threadNumber = i;

                results.add(pool.submit(() ->
                        tryToUpdate(tx, eventId, threadNumber, allLoaded)
                ));
            }

            int wins = 0;
            int conflicts = 0;

            for (Future<Boolean> result : results) {
                if (result.get(15, TimeUnit.SECONDS)) {
                    wins++;
                } else {
                    conflicts++;
                }
            }

            assertThat(wins).isEqualTo(1);
            assertThat(conflicts).isEqualTo(1);

        } finally {
            pool.shutdownNow();
        }

        Event finalEvent = eventRepository.findById(eventId).orElseThrow();

        assertThat(finalEvent.getVersion()).isEqualTo(1L);
        assertThat(finalEvent.getTitle())
                .isIn("Concert Updated By Thread 0",
                        "Concert Updated By Thread 1");
    }

    private boolean tryToUpdate(
            TransactionTemplate tx,
            Long eventId,
            int threadNumber,
            CyclicBarrier allLoaded) {

        try {
            tx.executeWithoutResult(status -> {

                Event event = eventRepository.findById(eventId)
                        .orElseThrow();

                // Both transactions must load the event before either updates it.
                awaitOthers(allLoaded);

                event.updateDetails(
                        "Concert Updated By Thread " + threadNumber,
                        "MUSIC",
                        Instant.parse("2027-06-01T18:00:00Z")
                );
            });

            return true;

        } catch (OptimisticLockingFailureException e) {
            return false;
        }
    }

    private void awaitOthers(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Concurrency test synchronization failed", e);
        }
    }

    @AfterEach
    void cleanUp() {
        eventRepository.deleteAll();
        venueRepository.deleteAll();
    }
}
