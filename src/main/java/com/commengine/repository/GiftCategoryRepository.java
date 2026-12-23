package com.commengine.repository;

import com.commengine.entity.GiftCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface GiftCategoryRepository extends JpaRepository<GiftCategory, String> {

    List<GiftCategory> findAllByOrderBySortOrderAscCreatedAtAsc();

    boolean existsByNameIgnoreCase(String name);

    boolean existsByIdAndLuckyTrue(String id);

    boolean existsByNameIgnoreCaseAndIdNot(String name, String id);
}
