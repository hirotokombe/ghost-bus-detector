package com.hirokombe.ghostbus.realtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;

import static com.hirokombe.ghostbus.realtime.FeedType.TRIP_UPDATES;
import static com.hirokombe.ghostbus.realtime.FeedType.VEHICLE_POSITIONS;

// One poll of one feed: download, decode, save (unless already saved) and record the attempt in feed_polls
@Component
public class RealtimePoller {

    private static final Logger log = LoggerFactory.getLogger(RealtimePoller.class);

    private final RealtimeFeedClient client;
    private final GtfsRealtimeDecoder decoder;
    private final ObservationRepository observations;
    private final FeedPollRepository polls;
    private final TransactionTemplate transaction;
    private final String vehiclePositionsUrl;
    private final String tripUpdatesUrl;

    public RealtimePoller(RealtimeFeedClient client,
                          GtfsRealtimeDecoder decoder,
                          ObservationRepository observations,
                          FeedPollRepository polls,
                          PlatformTransactionManager transactionManager,
                          @Value("${ghostbus.realtime.vehicle-positions-url}") String vehiclePositionsUrl,
                          @Value("${ghostbus.realtime.trip-updates-url}") String tripUpdatesUrl) {
        this.client = client;
        this.decoder = decoder;
        this.observations = observations;
        this.polls = polls;
        this.transaction = new TransactionTemplate(transactionManager);
        this.vehiclePositionsUrl = vehiclePositionsUrl;
        this.tripUpdatesUrl = tripUpdatesUrl;
    }

    public void pollVehiclePositions(Instant polledAt) {
        long start = System.nanoTime();
        try {
            FeedResponse response = client.fetch(vehiclePositionsUrl);
            if (response.status() != 200) {
                polls.insert(FeedPoll.failed(VEHICLE_POSITIONS, polledAt, response.status(), "HTTP " + response.status()));
                log.warn("Vehicle positions: HTTP {}", response.status());
                return;
            }
            DecodedFeed<VehicleObservation> feed = decoder.decodeVehiclePositions(response.body());
            boolean seenBefore = alreadySaved(VEHICLE_POSITIONS, feed.feedTimestamp());
            transaction.executeWithoutResult(status -> {
                if (!seenBefore) {
                    observations.insertVehicles(polledAt, feed.observations());
                }
                polls.insert(FeedPoll.succeeded(VEHICLE_POSITIONS, polledAt, feed.feedTimestamp(), feed.observations().size()));
            });
            log.info("Vehicle positions: {} vehicles, feed built at {}, {}, {} ms",
                    feed.observations().size(), feed.feedTimestamp(),
                    seenBefore ? "already saved" : "saved", millisSince(start));
        } catch (RuntimeException e) {
            recordFailure(VEHICLE_POSITIONS, polledAt, e);
        }
    }

    public void pollTripUpdates(Instant polledAt) {
        long start = System.nanoTime();
        try {
            FeedResponse response = client.fetch(tripUpdatesUrl);
            if (response.status() != 200) {
                polls.insert(FeedPoll.failed(TRIP_UPDATES, polledAt, response.status(), "HTTP " + response.status()));
                log.warn("Trip updates: HTTP {}", response.status());
                return;
            }
            DecodedFeed<TripUpdateObservation> feed = decoder.decodeTripUpdates(response.body());
            boolean seenBefore = alreadySaved(TRIP_UPDATES, feed.feedTimestamp());
            transaction.executeWithoutResult(status -> {
                if (!seenBefore) {
                    observations.insertTripUpdates(polledAt, feed.observations());
                }
                polls.insert(FeedPoll.succeeded(TRIP_UPDATES, polledAt, feed.feedTimestamp(), feed.observations().size()));
            });
            log.info("Trip updates: {} trips, feed built at {}, {}, {} ms",
                    feed.observations().size(), feed.feedTimestamp(),
                    seenBefore ? "already saved" : "saved", millisSince(start));
        } catch (RuntimeException e) {
            recordFailure(TRIP_UPDATES, polledAt, e);
        }
    }

    // True if this exact feed (same timestamp) was already saved by an earlier poll
    private boolean alreadySaved(FeedType feedType, Instant feedTimestamp) {
        return feedTimestamp != null
                && polls.latestFeedTimestamp(feedType).equals(Optional.of(feedTimestamp));
    }

    // Logs the failure and records it; if even that fails (e.g. database down), only logs
    private void recordFailure(FeedType feedType, Instant polledAt, RuntimeException e) {
        log.warn("{} poll failed: {}", feedType, e.toString());
        try {
            polls.insert(FeedPoll.failed(feedType, polledAt, null, e.toString()));
        } catch (RuntimeException databaseError) {
            log.warn("Could not record the failed {} poll: {}", feedType, databaseError.toString());
        }
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}