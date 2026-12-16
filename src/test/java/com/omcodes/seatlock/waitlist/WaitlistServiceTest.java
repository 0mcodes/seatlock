package com.omcodes.seatlock.waitlist;

import com.omcodes.seatlock.TestcontainersConfiguration;
import com.omcodes.seatlock.booking.HoldService;
import com.omcodes.seatlock.common.exception.ConflictException;
import com.omcodes.seatlock.common.exception.ResourceNotFoundException;
import com.omcodes.seatlock.support.MutableClock;
import com.omcodes.seatlock.support.TestClockConfig;
import com.omcodes.seatlock.support.TestData;
import com.omcodes.seatlock.support.TestData.Fixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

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
class WaitlistServiceTest {

    private static final Instant START = Instant.parse("2027-01-01T10:00:00Z");

    @Autowired private TestData data;
    @Autowired private HoldService holdService;
    @Autowired private WaitlistService waitlistService;
    @Autowired private WaitlistEntryRepository waitlistEntryRepository;
    @Autowired private MutableClock clock;

    @BeforeEach
    void resetClock() {
        clock.set(START);
    }

    @AfterEach
    void cleanUp() {
        data.cleanUp();
    }

    private Fixture soldOutEvent(int seatCount) {
        Fixture f = data.createEvent(seatCount);
        Long holder = data.createUser("holder");
        holdService.holdSeats(holder, f.eventId(), f.seatIds());
        return f;
    }

    @Test
    void joinsASoldOutEvent_inQueueOrder() {
        Fixture f = soldOutEvent(1);
        Long priya = data.createUser("priya");
        Long rahul = data.createUser("rahul");

        WaitlistResult first = waitlistService.join(priya, f.eventId());
        WaitlistResult second = waitlistService.join(rahul, f.eventId());

        assertThat(first.status()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(first.created()).isTrue();
        assertThat(first.position()).isEqualTo(1);
        assertThat(second.position()).isEqualTo(2);
    }

    @Test
    void joiningTwice_returnsTheSameEntry() {
        Fixture f = soldOutEvent(1);
        Long priya = data.createUser("priya");

        WaitlistResult first = waitlistService.join(priya, f.eventId());
        WaitlistResult again = waitlistService.join(priya, f.eventId());

        assertThat(again.created()).isFalse();
        assertThat(again.entryId()).isEqualTo(first.entryId());
        assertThat(waitlistEntryRepository.count()).isEqualTo(1);
    }

    @Test
    void cannotJoinWhileSeatsAreAvailable() {
        Fixture f = data.createEvent(2);
        Long priya = data.createUser("priya");

        assertThatThrownBy(() -> waitlistService.join(priya, f.eventId()))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("still available");

        assertThat(waitlistEntryRepository.count()).isZero();
    }

    @Test
    void leavingMovesEveryoneBehindYouUp() {
        Fixture f = soldOutEvent(1);
        Long priya = data.createUser("priya");
        Long rahul = data.createUser("rahul");
        Long asha = data.createUser("asha");
        waitlistService.join(priya, f.eventId());
        waitlistService.join(rahul, f.eventId());
        assertThat(waitlistService.join(asha, f.eventId()).position()).isEqualTo(3);

        waitlistService.leave(rahul, f.eventId());

        WaitlistResult ashaNow = waitlistService.join(asha, f.eventId());
        assertThat(ashaNow.created()).isFalse();
        assertThat(ashaNow.position()).isEqualTo(2);
        assertThat(waitlistEntryRepository.count()).isEqualTo(2);
    }

    @Test
    void leavingWhenNotOnTheList_isNotFound() {
        Fixture f = soldOutEvent(1);
        Long priya = data.createUser("priya");

        assertThatThrownBy(() -> waitlistService.leave(priya, f.eventId()))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void simultaneousJoinsBySameUser_createExactlyOneEntry() throws Exception {
        Fixture f = soldOutEvent(1);
        Long priya = data.createUser("priya");
        int threads = 5;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<WaitlistResult> results = new ArrayList<>();

        try {
            List<Future<WaitlistResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return waitlistService.join(priya, f.eventId());
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<WaitlistResult> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(results.stream().map(WaitlistResult::entryId).distinct().count()).isEqualTo(1);
        assertThat(results.stream().filter(WaitlistResult::created).count()).isEqualTo(1);
        assertThat(waitlistEntryRepository.count()).isEqualTo(1);
    }

    @Test
    void rejoiningAfterExpiryIsAllowed_butDuplicateActiveEntriesAreNot() {
        Fixture f = data.createEvent(1);
        Long priya = data.createUser("priya");

        WaitlistEntry first = data.enqueue(f.eventId(), priya);
        first.markNotified();
        first.expire();
        waitlistEntryRepository.save(first);

        data.enqueue(f.eventId(), priya);

        assertThatThrownBy(() -> data.enqueue(f.eventId(), priya))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(waitlistEntryRepository.count()).isEqualTo(2);
    }
}