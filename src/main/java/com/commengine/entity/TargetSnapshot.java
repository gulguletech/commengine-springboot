package com.commengine.entity;

import jakarta.persistence.*;

/** The target that applied in one 15-day cycle, so later edits don't rewrite history. */
@Entity
@Table(name = "target_snapshots", indexes = @Index(name = "idx_target_snapshot_cycle", columnList = "cycle_start"))
public class TargetSnapshot {
    /** cycleStart|key */
    @Id
    @Column(length = 140)
    private String id;
    @Column(name = "cycle_start", nullable = false, length = 10)
    private String cycleStart;
    /** SA:<userId>, AG:<superAdminId> or LEVEL:<number> */
    @Column(name = "target_key", nullable = false, length = 120)
    private String key;
    @Column(nullable = false)
    private long target;

    protected TargetSnapshot() {}

    public TargetSnapshot(String cycleStart, String key, long target) {
        this.id = cycleStart + "|" + key;
        this.cycleStart = cycleStart;
        this.key = key;
        this.target = target;
    }

    public String getCycleStart() { return cycleStart; }
    public String getKey() { return key; }
    public long getTarget() { return target; }
}
