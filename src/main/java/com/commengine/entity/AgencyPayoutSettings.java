package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Single row (id = 1), edited from the admin panel. */
@Entity
@Table(name = "agency_payout_settings")
@Getter
@Setter
@NoArgsConstructor
public class AgencyPayoutSettings {
    @Id
    private int id = 1;
    /** Off until an admin turns it on: nothing is converted before that. */
    @Column(nullable = false)
    private boolean enabled = false;
    /** First cycle to convert (set when switched on). Earlier cycles are never touched. */
    @Column(name = "start_cycle", length = 10)
    private String startCycle;
    @Column(name = "host_remainder_percent", nullable = false)
    private int hostRemainderPercent = 50;
    @Column(name = "agency_remainder_percent", nullable = false)
    private int agencyRemainderPercent = 50;
    @Column(name = "show_dollar_wallet", nullable = false)
    private boolean showDollarWallet = true;
}
