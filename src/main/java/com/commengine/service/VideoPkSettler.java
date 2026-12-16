package com.commengine.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Ends live-video PK battles when their time is up (or a live closed / the guest left the mic). */
@Component
public class VideoPkSettler {

    private static final Logger log = LoggerFactory.getLogger(VideoPkSettler.class);
    private final VideoPkService pk;

    public VideoPkSettler(VideoPkService pk) {
        this.pk = pk;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 5000)
    public void run() {
        try {
            pk.sweep();
        } catch (Exception e) {
            log.warn("Video PK sweep failed: {}", e.toString());
        }
    }
}
