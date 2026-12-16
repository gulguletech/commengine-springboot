package com.commengine.repository;

import com.commengine.entity.RoleDefaultItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RoleDefaultItemRepository extends JpaRepository<RoleDefaultItem, String> {
    List<RoleDefaultItem> findByRoleOrderBySortOrderAscCreatedAtAsc(String role);

    Optional<RoleDefaultItem> findByRoleAndKindAndTargetId(String role, String kind, String targetId);
}
