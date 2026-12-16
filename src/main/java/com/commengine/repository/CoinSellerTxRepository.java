package com.commengine.repository;

import com.commengine.entity.CoinSellerTx;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface CoinSellerTxRepository extends JpaRepository<CoinSellerTx, String> {
    List<CoinSellerTx> findBySellerPkOrderByCreatedAtDesc(String sellerPk, Pageable pageable);

    @Query("select coalesce(sum(t.amount), 0) from CoinSellerTx t where t.sellerPk = :pk and t.type = :type")
    long sumByType(@Param("pk") String pk, @Param("type") String type);

    long countBySellerPkAndType(String sellerPk, String type);
}
