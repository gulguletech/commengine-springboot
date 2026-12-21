package com.commengine.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * A host added straight under a manager has no super admin, so direct_hosts.super_admin_id must allow empty.
 * Hibernate's "update" never relaxes an old NOT NULL, so do it once here. Safe to repeat.
 */
@Component
public class ManagerStartup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ManagerStartup.class);
    private final JdbcTemplate jdbc;

    public ManagerStartup(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbc.execute("alter table direct_hosts alter column super_admin_id drop not null");
        } catch (Exception e) {
            log.warn("Could not relax direct_hosts.super_admin_id (it may already be nullable): {}", e.toString());
        }
    }
}
