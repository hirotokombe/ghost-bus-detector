package com.hirokombe.ghostbus.realtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

// Polls both realtime feeds every 30 s; RealtimePoller does the work and never throws
@Component
@ConditionalOnProperty(name = "ghostbus.realtime.enabled", havingValue = "true")
public class RealtimePollJob {

    private static final Logger log = LoggerFactory.getLogger(RealtimePollJob.class);

    private final RealtimePoller poller;
    private final FeedHealthService feedHealth;

    public RealtimePollJob(RealtimePoller poller, FeedHealthService feedHealth) {
        this.poller = poller;
        this.feedHealth = feedHealth;
    }

    @Scheduled(initialDelayString = "${ghostbus.realtime.initial-delay}",
            fixedDelayString = "${ghostbus.realtime.interval}")
    public void poll() {
        poller.pollVehiclePositions(Instant.now());
        poller.pollTripUpdates(Instant.now());
        try {
            log.info("Feeds healthy since {}", feedHealth.current(Instant.now()).healthySince());
        } catch (RuntimeException e) {
            log.warn("Could not work out feed health: {}", e.toString());
        }
    }
}