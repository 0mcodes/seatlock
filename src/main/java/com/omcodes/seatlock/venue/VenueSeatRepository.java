package com.omcodes.seatlock.venue;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface VenueSeatRepository extends JpaRepository<VenueSeat, Long> {

    List<VenueSeat> findByVenueId(Long venueId);
    long countByVenueId(Long venueId);

    @Query("select distinct vs.tier from VenueSeat vs where vs.venue.id = :venueId")
    List<String> findDistinctTiersByVenueId(@Param("venueId") Long venueId);
}