package com.commengine.repository;

import com.commengine.entity.Gift;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface GiftRepository extends JpaRepository<Gift, String> {

    List<Gift> findByActiveTrueOrderBySortOrderAscPriceAscCreatedAtAsc();

    List<Gift> findAllByOrderBySortOrderAscPriceAscCreatedAtAsc();

    long countByCategoryId(String categoryId);

    /** Deleting a category must not delete its gifts: they just become uncategorized (still under "All"). */
    @Modifying
    @Query("update Gift g set g.categoryId = null where g.categoryId = :categoryId")
    int clearCategory(@Param("categoryId") String categoryId);
}
