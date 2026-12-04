package com.hirokombe.ghostbus.realtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// Downloads and decodes both realtime feeds every 30 s. A failed poll is logged; the next one tries again.
@Component
@ConditionalOnProperty(name = "ghostbus.realtime.enabled", havingValue = "true")
public class RealtimePollJob {

    private static final Logger log = LoggerFactory.getLogger(RealtimePollJob.class);

    private final RealtimeFeedClient client;
    private final GtfsRealtimeDecoder decoder;
    private final String vehiclePositionsUrl;
    private final String tripUpdatesUrl;

    public RealtimePollJob(RealtimeFeedClient client,
                           GtfsRealtimeDecoder decoder,
                           @Value("${ghostbus.realtime.vehicle-positions-url}") String vehiclePositionsUrl,
                           @Value("${ghostbus.realtime.trip-updates-url}") String tripUpdatesUrl) {
        this.client = client;
        this.decoder = decoder;
        this.vehiclePositionsUrl = vehiclePositionsUrl;
        this.tripUpdatesUrl = tripUpdatesUrl;
    }

    @Scheduled(initialDelayString = "${ghostbus.realtime.initial-delay}",
            fixedDelayString = "${ghostbus.realtime.interval}")
    public void poll() {
        pollVehiclePositions();
        pollTripUpdates();
    }

    private void pollVehiclePositions() {
        long start = System.nanoTime();
        try {
            FeedResponse response = client.fetch(vehiclePositionsUrl);
            if (response.status() != 200) {
                log.warn("Vehicle positions: HTTP {}", response.status());
                return;
            }
            DecodedFeed<VehicleObservation> feed = decoder.decodeVehiclePositions(response.body());
            log.info("Vehicle positions: {} vehicles, feed built at {}, {} ms",
                    feed.observations().size(), feed.feedTimestamp(), (System.nanoTime() - start) / 1_000_000);
        } catch (RuntimeException e) {
            log.warn("Vehicle positions poll failed: {}", e.toString());
        }
    }

    private void pollTripUpdates() {
        long start = System.nanoTime();
        try {
            FeedResponse response = client.fetch(tripUpdatesUrl);
            if (response.status() != 200) {
                log.warn("Trip updates: HTTP {}", response.status());
                return;
            }
            DecodedFeed<TripUpdateObservation> feed = decoder.decodeTripUpdates(response.body());
            log.info("Trip updates: {} trips, feed built at {}, {} ms",
                    feed.observations().size(), feed.feedTimestamp(), (System.nanoTime() - start) / 1_000_000);
        } catch (RuntimeException e) {
            log.warn("Trip updates poll failed: {}", e.toString());
        }
    }
}