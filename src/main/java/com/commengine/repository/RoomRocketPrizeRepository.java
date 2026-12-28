package com.commengine.repository;

import com.commengine.entity.RoomRocketPrize;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RoomRocketPrizeRepository extends JpaRepository<RoomRocketPrize, String> {
    List<RoomRocketPrize> findByLevelOrderByCreatedAtAsc(int level);
}
