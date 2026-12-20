package com.commengine.repository;

import com.commengine.entity.VipGrant;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface VipGrantRepository extends JpaRepository<VipGrant, String> {

    Optional<VipGrant> findByUserIdAndLevel(String userId, int level);

    List<VipGrant> findByUserIdAndExpiresAtAfter(String userId, Instant now);

    List<VipGrant> findByExpiresAtAfterOrderByExpiresAtDesc(Instant now, Pageable pageable);

    List<VipGrant> findByLevelAndExpiresAtAfterOrderByExpiresAtDesc(int level, Instant now, Pageable pageable);

    @Query("select g.level, count(g) from VipGrant g where g.expiresAt > :now group by g.level")
    List<Object[]> countActiveByLevel(@Param("now") Instant now);

    @Modifying
    @Query("delete from VipGrant g where g.userId = :userId")
    int deleteByUserId(@Param("userId") String userId);
}
