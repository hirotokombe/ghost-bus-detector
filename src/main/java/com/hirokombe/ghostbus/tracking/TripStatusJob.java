package com.hirokombe.ghostbus.tracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

// Decides every unfinished trip every 30 s; a failed run is logged and the next one tries again
@Component
@ConditionalOnProperty(name = "ghostbus.runner.enabled", havingValue = "true")
public class TripStatusJob {

    private static final Logger log = LoggerFactory.getLogger(TripStatusJob.class);

    private final TripStatusRunner runner;

    public TripStatusJob(TripStatusRunner runner) {
        this.runner = runner;
    }

    @Scheduled(initialDelayString = "${ghostbus.runner.initial-delay}",
            fixedDelayString = "${ghostbus.runner.interval}")
    public void decideStatuses() {
        try {
            runner.run(Instant.now());
        } catch (RuntimeException e) {
            log.error("Trip status run failed", e);
        }
    }
}