package com.commengine.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Pays Rocket winners (auto-escapes mid-flight, finished rounds) every second, even if nobody has the game open. */
@Component
public class RocketSettler {

    private static final Logger log = LoggerFactory.getLogger(RocketSettler.class);
    private final RocketService service;

    public RocketSettler(RocketService service) {
        this.service = service;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 6000)
    public void run() {
        try {
            service.settleDue();
        } catch (Exception e) {
            log.warn("Rocket settle failed: {}", e.getMessage());
        }
    }
}
