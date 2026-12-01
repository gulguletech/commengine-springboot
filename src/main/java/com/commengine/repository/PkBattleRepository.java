package com.commengine.repository;

import com.commengine.entity.PkBattle;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PkBattleRepository extends JpaRepository<PkBattle, String> {

    Optional<PkBattle> findFirstByRoomIdAndStatus(String roomId, String status);

    /** The RUNNING battle this room is in: one it started (1V1 / MULTI) or either side of a ROOM battle. */
    @Query("select b from PkBattle b where b.status = 'RUNNING' and (b.roomId = :roomId or exists "
            + "(select 1 from PkParticipant p where p.battleId = b.id and p.roomId = :roomId)) order by b.startedAt desc")
    List<PkBattle> findRunningForRoom(@Param("roomId") String roomId);

    List<PkBattle> findByStatusAndEndsAtLessThanEqual(String status, Instant time);

    List<PkBattle> findByStatus(String status);
}
