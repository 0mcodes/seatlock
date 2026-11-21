package com.omcodes.seatlock.event;

import com.omcodes.seatlock.TestcontainersConfiguration;
import com.omcodes.seatlock.venue.Venue;
import com.omcodes.seatlock.venue.VenueRepository;
import com.omcodes.seatlock.venue.VenueSeat;
import com.omcodes.seatlock.venue.VenueSeatRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(TestcontainersConfiguration.class)

class EventSeatConcurrencyTest {

    private static final int USERS =  10;

    @Autowired private VenueRepository venueRepository;
    @Autowired private VenueSeatRepository venueSeatRepository;
    @Autowired private EventSeatRepository eventSeatRepository;
    @Autowired private EventRepository eventRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void tenUsersRaceForOneSeat_exactlyOneWins() throws Exception{
        Long seatId = createSeat();
        CyclicBarrier allLoaded = new CyclicBarrier(USERS);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(USERS);

        try{
            List<Future<Boolean>> results = new ArrayList<>();
            for(int i=0;i<USERS;i++){
                results.add(pool.submit(()->tryToHold(tx,seatId,allLoaded)));
            }

            int wins = 0;
            int conflicts = 0;

            for(Future<Boolean> result:results){
                if(result.get(15,TimeUnit.SECONDS)){
                    wins++;
                }else{
                    conflicts++;
                }
            }

            assertThat(wins).isEqualTo(1);
            assertThat(conflicts).isEqualTo(USERS-1);
        }finally {
            pool.shutdownNow();
        }

        EventSeat finalSeat = eventSeatRepository.findById(seatId).orElseThrow();
        assertThat(finalSeat.getStatus()).isEqualTo(SeatStatus.HELD);
        assertThat(finalSeat.getVersion()).isEqualTo(1L);
    }

    private boolean tryToHold(TransactionTemplate tx, Long seatId,CyclicBarrier allLoaded){
        try{
            tx.executeWithoutResult(status->{
                EventSeat seat = eventSeatRepository.findById(seatId).orElseThrow();
                awaitOthers(allLoaded);
                seat.hold();
            });
            return true;
        }   catch (OptimisticLockingFailureException e){
            return false;
        }
    }

    private void awaitOthers(CyclicBarrier barrier){
        try{
            barrier.await(10,TimeUnit.SECONDS);
        }catch (Exception e){
            throw new IllegalStateException("Threads did not reach the barrier",e);
        }
    }

    private Long createSeat(){
        Venue venue = venueRepository.save(new Venue("Test Arena","Mumbai","1 test road"));
        VenueSeat venueSeat = venueSeatRepository.save(new VenueSeat(venue,"A","1",1,"STANDARD"));
        Event event = eventRepository.save(
                new Event(venue,"Test Concert","Music",Instant.parse("2027-01-01T18:00:00Z")));
        EventSeat seat = eventSeatRepository.save(new EventSeat(event,venueSeat,new BigDecimal(500.00)));
        return seat.getId();
    }

    @AfterEach
    void cleanUp(){
        eventSeatRepository.deleteAll();
        eventRepository.deleteAll();
        venueSeatRepository.deleteAll();
        venueRepository.deleteAll();
    }

}
