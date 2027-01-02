package com.commengine.repository;

import com.commengine.entity.UserBlock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface UserBlockRepository extends JpaRepository<UserBlock, String> {

    boolean existsByBlockerIdAndBlockedId(String blockerId, String blockedId);

    /** True if either one has blocked the other. */
    @Query("select count(b) > 0 from UserBlock b where (b.blockerId = :a and b.blockedId = :b) or (b.blockerId = :b and b.blockedId = :a)")
    boolean isBlockedEitherWay(@Param("a") String a, @Param("b") String b);

    /** Ids of people `userId` has blocked, newest first. */
    @Query("select b.blockedId from UserBlock b where b.blockerId = :userId order by b.createdAt desc")
    List<String> blockedIds(@Param("userId") String userId);

    @Modifying
    @Query("delete from UserBlock b where b.blockerId = :blockerId and b.blockedId = :blockedId")
    int unblock(@Param("blockerId") String blockerId, @Param("blockedId") String blockedId);
}
