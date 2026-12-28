package com.commengine.repository;

import com.commengine.entity.AgencyPayout;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AgencyPayoutRepository extends JpaRepository<AgencyPayout, String> {
    boolean existsByUserIdAndCycleStart(String userId, String cycleStart);
    List<AgencyPayout> findByCycleStart(String cycleStart);
    List<AgencyPayout> findByUserIdOrOwnerIdOrderByCycleStartDesc(String userId, String ownerId);
}
