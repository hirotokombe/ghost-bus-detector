package com.hirokombe.ghostbus.realtime;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

// Polls both realtime feeds every 30 s; RealtimePoller does the work and never throws
@Component
@ConditionalOnProperty(name = "ghostbus.realtime.enabled", havingValue = "true")
public class RealtimePollJob {

    private final RealtimePoller poller;

    public RealtimePollJob(RealtimePoller poller) {
        this.poller = poller;
    }

    @Scheduled(initialDelayString = "${ghostbus.realtime.initial-delay}",
            fixedDelayString = "${ghostbus.realtime.interval}")
    public void poll() {
        poller.pollVehiclePositions(Instant.now());
        poller.pollTripUpdates(Instant.now());
    }
}