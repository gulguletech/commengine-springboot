package com.commengine.repository;

import com.commengine.entity.OfficialMessage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface OfficialMessageRepository extends JpaRepository<OfficialMessage, String> {

    /** A user's own messages plus broadcasts sent after they joined. */
    @Query("select m from OfficialMessage m where m.userId = :uid or (m.userId is null and m.createdAt >= :joined) order by m.createdAt desc")
    List<OfficialMessage> forUser(@Param("uid") String userId, @Param("joined") Instant joined, Pageable page);

    @Query("select count(m) from OfficialMessage m where (m.userId = :uid or (m.userId is null and m.createdAt >= :joined)) and m.fromUser = false and m.createdAt > :after")
    long countNewer(@Param("uid") String userId, @Param("joined") Instant joined, @Param("after") Instant after);

    List<OfficialMessage> findByUserIdOrderByCreatedAtDesc(String userId, Pageable page);

    List<OfficialMessage> findByUserIdIsNullOrderByCreatedAtDesc(Pageable page);

    long countByUserIdAndFromUserTrueAndCreatedAtAfter(String userId, Instant after);

    /** rows of [userId, lastAt, unseen] for users who have written in, newest first */
    @Query("select m.userId, max(m.createdAt), sum(case when m.fromUser = true and m.seenByAdmin = false then 1 else 0 end) "
            + "from OfficialMessage m where m.userId is not null group by m.userId "
            + "having sum(case when m.fromUser = true then 1 else 0 end) > 0 order by max(m.createdAt) desc")
    List<Object[]> threads(Pageable page);

    @Modifying
    @Query("update OfficialMessage m set m.seenByAdmin = true where m.userId = :uid and m.fromUser = true and m.seenByAdmin = false")
    void markSeen(@Param("uid") String userId);
}
