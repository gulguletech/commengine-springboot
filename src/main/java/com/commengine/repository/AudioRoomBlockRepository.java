package com.commengine.repository;

import com.commengine.entity.AudioRoomBlock;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AudioRoomBlockRepository extends JpaRepository<AudioRoomBlock, String> {

    boolean existsByRoomIdAndUserId(String roomId, String userId);
}
