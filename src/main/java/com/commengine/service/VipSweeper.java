package com.commengine.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every minute: users whose VIP level just ended fall back to the lower level they still hold (or none). */
@Component
public class VipSweeper {

    private final VipService vip;

    public VipSweeper(VipService vip) {
        this.vip = vip;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 45_000)
    public void sweep() {
        vip.sweepExpired();
    }
}
