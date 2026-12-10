package com.omcodes.seatlock.waitlist;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WaitlistEntryRepository extends JpaRepository<WaitlistEntry, Long> {

    Optional<WaitlistEntry> findByEventIdAndUserIdAndStatusIn(Long eventId, Long userId,
                                                              Collection<WaitlistStatus> statuses);

    boolean existsByEventIdAndStatus(Long eventId, WaitlistStatus status);

    @Query("""
            select count(w) from WaitlistEntry w
            where w.event.id = :eventId
              and w.status = :status
              and (w.createdAt < :createdAt or (w.createdAt = :createdAt and w.id < :id))
            """)
    long countAhead(@Param("eventId") Long eventId,
                    @Param("status") WaitlistStatus status,
                    @Param("createdAt") Instant createdAt,
                    @Param("id") Long id);

    long countByEventIdAndStatus(Long eventId, WaitlistStatus status);

    @Query(value = """
            select * from waitlist_entries
            where event_id = :eventId
              and status = 'WAITING'
            order by created_at, id
            limit 1
            for update skip locked
            """, nativeQuery = true)
    Optional<WaitlistEntry> lockNextWaiting(@Param("eventId") Long eventId);

    @Query("""
            select es.id from EventSeat es
            where es.status = com.omcodes.seatlock.event.SeatStatus.AVAILABLE
              and es.event.status = com.omcodes.seatlock.event.EventStatus.ON_SALE
              and exists (select 1 from WaitlistEntry w
                          where w.event = es.event
                            and w.status = com.omcodes.seatlock.waitlist.WaitlistStatus.WAITING)
            order by es.id
            """)
    List<Long> findFreeSeatIdsForWaitingEvents(Pageable pageable);
}