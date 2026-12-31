package com.commengine.repository;

import com.commengine.entity.AgencyPayout;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface AgencyPayoutRepository extends JpaRepository<AgencyPayout, String> {
    boolean existsByUserIdAndCycleStart(String userId, String cycleStart);
    List<AgencyPayout> findByCycleStart(String cycleStart);
    List<AgencyPayout> findByUserIdOrOwnerIdOrderByCycleStartDesc(String userId, String ownerId);

    @Query("select p from AgencyPayout p where p.commissionDue = true and p.cycleStart < :before")
    List<AgencyPayout> findCommissionDue(@Param("before") String before);

    /** 1 for the caller that gets to pay this commission, 0 if it is already paid. */
    @Modifying
    @Query("update AgencyPayout p set p.commissionDue = false where p.id = :id and p.commissionDue = true")
    int claimCommission(@Param("id") String id);
}
