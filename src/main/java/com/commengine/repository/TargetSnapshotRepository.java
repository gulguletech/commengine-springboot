package com.commengine.repository;

import com.commengine.entity.TargetSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface TargetSnapshotRepository extends JpaRepository<TargetSnapshot, String> {
    List<TargetSnapshot> findByCycleStartIn(Collection<String> cycleStarts);
}
