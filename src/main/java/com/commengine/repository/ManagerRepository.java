package com.commengine.repository;

import com.commengine.entity.Manager;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ManagerRepository extends JpaRepository<Manager, String> {
    Optional<Manager> findByManagerId(String managerId);
    boolean existsByManagerId(String managerId);
    boolean existsByPhone(String phone);
}
