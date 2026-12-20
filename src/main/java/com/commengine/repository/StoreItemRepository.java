package com.commengine.repository;

import com.commengine.entity.StoreCategory;
import com.commengine.entity.StoreItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface StoreItemRepository extends JpaRepository<StoreItem, String> {

    List<StoreItem> findByCategoryAndActiveTrueOrderBySortOrderAscCreatedAtAsc(StoreCategory category);

    List<StoreItem> findAllByOrderByCategoryAscSortOrderAscCreatedAtAsc();

    List<StoreItem> findByCategoryOrderBySortOrderAscCreatedAtAsc(StoreCategory category);

    List<StoreItem> findByVipOnlyTrue();

    /** Old VIP items (made before VIP levels existed) become level 5. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update StoreItem i set i.vipLevel = 5 where i.vipOnly = true and i.vipLevel is null")
    int migrateLegacyVipItems();
}
