package com.commengine.repository;

import com.commengine.entity.SellerPayout;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface SellerPayoutRepository extends JpaRepository<SellerPayout, String> {
    List<SellerPayout> findByUserIdOrderByCreatedAtDesc(String userId);
    List<SellerPayout> findBySellerPkAndStatusOrderByCreatedAtAsc(String sellerPk, String status);
    List<SellerPayout> findBySellerPkAndStatusOrderByPaidAtDesc(String sellerPk, String status, Pageable pageable);
    Optional<SellerPayout> findByUserIdAndRequestId(String userId, String requestId);

    /** Only the assigned seller, and only once: returns 0 otherwise. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update SellerPayout p set p.status = 'PAID', p.paidAt = :at where p.id = :id and p.sellerPk = :pk and p.status = 'PENDING'")
    int markPaid(@Param("id") String id, @Param("pk") String sellerPk, @Param("at") Instant at);
}
