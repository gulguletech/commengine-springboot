package com.commengine.repository;

import com.commengine.entity.RoomRocketLaunch;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;

public interface RoomRocketLaunchRepository extends JpaRepository<RoomRocketLaunch, String> {
    List<RoomRocketLaunch> findByRoomIdAndDay(String roomId, LocalDate day);
}
