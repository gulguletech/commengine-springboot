package com.commengine.repository;

import com.commengine.entity.DollarTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;

public interface DollarTransactionRepository extends JpaRepository<DollarTransaction, String> {
    List<DollarTransaction> findByUserIdOrderByCreatedAtDesc(String userId);

    @Query("select coalesce(sum(t.amount), 0) from DollarTransaction t where t.userId = :userId")
    BigDecimal balance(@Param("userId") String userId);
}
