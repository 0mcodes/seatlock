package com.omcodes.seatlock.waitlist;

import com.omcodes.seatlock.TestcontainersConfiguration;
import com.omcodes.seatlock.booking.BookingResult;
import com.omcodes.seatlock.booking.BookingService;
import com.omcodes.seatlock.booking.BookingStatus;
import com.omcodes.seatlock.booking.HoldExpiryService;
import com.omcodes.seatlock.booking.HoldService;
import com.omcodes.seatlock.booking.SeatHoldRepository;
import com.omcodes.seatlock.common.exception.SeatUnavailableException;
import com.omcodes.seatlock.event.SeatStatus;
import com.omcodes.seatlock.support.MutableClock;
import com.omcodes.seatlock.support.TestClockConfig;
import com.omcodes.seatlock.support.TestData;
import com.omcodes.seatlock.support.TestData.Fixture;
import com.omcodes.seatlock.waitlist.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "seatlock.hold.ttl=PT10M")
@Import({TestcontainersConfiguration.class, TestClockConfig.class})
class WaitlistPromotionTest {

    private static final Instant START = Instant.parse("2027-01-01T10:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(10);

    @Autowired private TestData data;
    @Autowired private HoldService holdService;
    @Autowired private BookingService bookingService;
    @Autowired private WaitlistService waitlistService;
    @Autowired private HoldExpiryService holdExpiryService;
    @Autowired private WaitlistEntryRepository waitlistEntryRepository;
    @Autowired private SeatHoldRepository seatHoldRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private MutableClock clock;

    @BeforeEach
    void resetClock() {
        clock.set(START);
    }

    @AfterEach
    void cleanUp() {
        data.cleanUp();
    }

    private <T> T inTx(Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    private Long holderOf(Long seatId) {
        return inTx(() -> seatHoldRepository.findByEventSeatIdIn(List.of(seatId)).get(0).getUser().getId());
    }

    private WaitlistStatus entryStatus(Long entryId) {
        return waitlistEntryRepository.findById(entryId).orElseThrow().getStatus();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the other transaction");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
    @Test
    void expiredSeatGoesToTheFirstWaiter() {
        Fixture f = data.createEvent(1);
        Long seat = f.seatIds().get(0);
        Long priya = data.createUser("priya");
        Long rahul = data.createUser("rahul");
        Long asha = data.createUser("asha");
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        WaitlistResult rahulEntry = waitlistService.join(rahul, f.eventId());
        WaitlistResult ashaEntry = waitlistService.join(asha, f.eventId());
        clock.advance(TTL);

        int released = holdExpiryService.sweep();

        assertThat(released).isEqualTo(1);
        assertThat(data.statusOf(seat)).isEqualTo(SeatStatus.HELD);
        assertThat(holderOf(seat)).isEqualTo(rahul);
        assertThat(entryStatus(rahulEntry.entryId())).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(entryStatus(ashaEntry.entryId())).isEqualTo(WaitlistStatus.WAITING);
        assertThat(seatHoldRepository.count()).isEqualTo(1);
        Instant expiresAt = inTx(() -> seatHoldRepository.findAll().get(0).getExpiresAt());
        assertThat(expiresAt).isEqualTo(START.plus(TTL).plus(TTL));
    }

    @Test
    void waiterWhoBooksTheOfferedSeat_isFulfilled() {
        Fixture f = data.createEvent(1);
        Long seat = f.seatIds().get(0);
        Long priya = data.createUser("priya");
        Long rahul = data.createUser("rahul");
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        WaitlistResult entry = waitlistService.join(rahul, f.eventId());
        clock.advance(TTL);
        holdExpiryService.sweep();

        BookingResult booking = bookingService.confirm(rahul, f.eventId(), List.of(seat), "key-rahul");

        assertThat(booking.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(entryStatus(entry.entryId())).isEqualTo(WaitlistStatus.FULFILLED);
        assertThat(data.statusOf(seat)).isEqualTo(SeatStatus.BOOKED);
        assertThat(seatHoldRepository.count()).isZero();
    }

    @Test
    void unclaimedOffer_expiresAndPassesToTheNextWaiter() {
        Fixture f = data.createEvent(1);
        Long seat = f.seatIds().get(0);
        Long priya = data.createUser("priya");
        Long rahul = data.createUser("rahul");
        Long asha = data.createUser("asha");
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        WaitlistResult rahulEntry = waitlistService.join(rahul, f.eventId());
        WaitlistResult ashaEntry = waitlistService.join(asha, f.eventId());

        clock.advance(TTL);
        holdExpiryService.sweep();
        assertThat(holderOf(seat)).isEqualTo(rahul);

        clock.advance(TTL);
        holdExpiryService.sweep();
        assertThat(entryStatus(rahulEntry.entryId())).isEqualTo(WaitlistStatus.EXPIRED);
        assertThat(entryStatus(ashaEntry.entryId())).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(holderOf(seat)).isEqualTo(asha);

        clock.advance(TTL);
        holdExpiryService.sweep();
        assertThat(entryStatus(ashaEntry.entryId())).isEqualTo(WaitlistStatus.EXPIRED);
        assertThat(data.statusOf(seat)).isEqualTo(SeatStatus.AVAILABLE);
        assertThat(seatHoldRepository.count()).isZero();
    }

    @Test
    void cancelledBookingHandsItsSeatToTheWaiter() {
        Fixture f = data.createEvent(1);
        Long seat = f.seatIds().get(0);
        Long priya = data.createUser("priya");
        Long rahul = data.createUser("rahul");
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        BookingResult booking = bookingService.confirm(priya, f.eventId(), List.of(seat), "key-priya");
        WaitlistResult entry = waitlistService.join(rahul, f.eventId());

        BookingResult cancelled = bookingService.cancel(priya, booking.bookingId());

        assertThat(cancelled.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(data.statusOf(seat)).isEqualTo(SeatStatus.HELD);
        assertThat(holderOf(seat)).isEqualTo(rahul);
        assertThat(entryStatus(entry.entryId())).isEqualTo(WaitlistStatus.NOTIFIED);
    }

    @Test
    void lazyReclaimBacksOff_whileSomeoneIsWaiting() {
        Fixture f = data.createEvent(1);
        Long seat = f.seatIds().get(0);
        Long priya = data.createUser("priya");
        Long rahul = data.createUser("rahul");
        Long asha = data.createUser("asha");
        holdService.holdSeats(priya, f.eventId(), List.of(seat));
        waitlistService.join(rahul, f.eventId());
        clock.advance(TTL);

        assertThatThrownBy(() -> holdService.holdSeats(asha, f.eventId(), List.of(seat)))
                .isInstanceOf(SeatUnavailableException.class);
        assertThat(holderOf(seat)).isEqualTo(priya);

        holdExpiryService.sweep();
        assertThat(holderOf(seat)).isEqualTo(rahul);
    }

    @Test
    void repairLoop_handsAFreeSeatToAWaiterWhoMissedTheWakeUp() {
        Fixture f = data.createEvent(1);
        Long seat = f.seatIds().get(0);
        Long rahul = data.createUser("rahul");
        WaitlistEntry entry = data.enqueue(f.eventId(), rahul);

        assertThat(holdExpiryService.reconcileWaitlists()).isEqualTo(1);

        assertThat(data.statusOf(seat)).isEqualTo(SeatStatus.HELD);
        assertThat(holderOf(seat)).isEqualTo(rahul);
        assertThat(entryStatus(entry.getId())).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(holdExpiryService.reconcileWaitlists()).isZero();
    }

    @Test
    void repairLoop_doesNothingWhenNobodyIsWaiting() {
        Fixture f = data.createEvent(2);

        assertThat(holdExpiryService.reconcileWaitlists()).isZero();

        assertThat(data.statusOf(f.seatIds().get(0))).isEqualTo(SeatStatus.AVAILABLE);
        assertThat(seatHoldRepository.count()).isZero();
    }

    @Test
    void lockNextWaitingSkipsRowsLockedByAnotherTransaction() throws Exception {
        Fixture f = data.createEvent(1);
        Long eventId = f.eventId();
        WaitlistEntry asha = data.enqueue(eventId, data.createUser("asha"));
        WaitlistEntry dev = data.enqueue(eventId, data.createUser("dev"));

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch firstHasLock = new CountDownLatch(1);
        CountDownLatch secondDone = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();

        try {
            Future<Long> first = pool.submit(() -> tx.execute(status -> {
                Long id = waitlistEntryRepository.lockNextWaiting(eventId).orElseThrow().getId();
                firstHasLock.countDown();
                await(secondDone);
                return id;
            }));
            assertThat(firstHasLock.await(10, TimeUnit.SECONDS)).isTrue();

            Long second = tx.execute(status ->
                    waitlistEntryRepository.lockNextWaiting(eventId).map(WaitlistEntry::getId).orElse(null));
            secondDone.countDown();

            assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo(asha.getId());
            assertThat(second).isEqualTo(dev.getId());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void twoSimultaneousSweeps_handEachFreedSeatToADifferentWaiter() throws Exception {
        Fixture f = data.createEvent(2);
        Long priya = data.createUser("priya");
        Long asha = data.createUser("asha");
        Long dev = data.createUser("dev");
        holdService.holdSeats(priya, f.eventId(), f.seatIds());
        WaitlistResult ashaEntry = waitlistService.join(asha, f.eventId());
        WaitlistResult devEntry = waitlistService.join(dev, f.eventId());
        clock.advance(TTL);

        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> sweeps = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                sweeps.add(pool.submit(() -> {
                    go.await();
                    return holdExpiryService.sweep();
                }));
            }
            go.countDown();
            for (Future<Integer> sweep : sweeps) {
                sweep.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(entryStatus(ashaEntry.entryId())).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(entryStatus(devEntry.entryId())).isEqualTo(WaitlistStatus.NOTIFIED);
        Set<Long> holders = new HashSet<>();
        f.seatIds().forEach(seat -> holders.add(holderOf(seat)));
        assertThat(holders).containsExactlyInAnyOrder(asha, dev);
        assertThat(seatHoldRepository.count()).isEqualTo(2);
        f.seatIds().forEach(seat -> assertThat(data.statusOf(seat)).isEqualTo(SeatStatus.HELD));
    }
}