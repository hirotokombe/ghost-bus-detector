package com.hirokombe.ghostbus.tracking;

import com.hirokombe.ghostbus.engine.FeedHealth;
import com.hirokombe.ghostbus.engine.TripStatus;
import com.hirokombe.ghostbus.engine.TripStatusRules;
import com.hirokombe.ghostbus.realtime.FeedHealthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// One run of the state engine: copy new sightings, decide every unfinished trip, save what changed
@Service
public class TripStatusRunner {

    private static final Logger log = LoggerFactory.getLogger(TripStatusRunner.class);

    // The first run after startup re-reads this far back, so sightings saved before it still count
    private static final Duration CATCH_UP = Duration.ofHours(12);

    private Instant lastRunAt;   // null until the first successful run

    private final SightingRepository sightings;
    private final TripFactsRepository trips;
    private final FeedHealthService feedHealth;
    private final TripStatusRules rules;
    private final TransactionTemplate transaction;
    private final ZoneId zone;
    private final Duration lookback;
    private final ArrivalLimits arrival;

    public TripStatusRunner(SightingRepository sightings,
                            TripFactsRepository trips,
                            FeedHealthService feedHealth,
                            TripStatusRules rules,
                            PlatformTransactionManager transactionManager,
                            @Value("${ghostbus.time-zone}") String timeZone,
                            @Value("${ghostbus.runner.lookback}") Duration lookback,
                            ArrivalLimits arrival) {
        this.sightings = sightings;
        this.trips = trips;
        this.feedHealth = feedHealth;
        this.rules = rules;
        this.transaction = new TransactionTemplate(transactionManager);
        this.zone = ZoneId.of(timeZone);
        this.lookback = lookback;
        this.arrival = arrival;
    }

    // Returns how many trips changed status
    public int run(Instant now) {
        long start = System.nanoTime();
        Instant since = (lastRunAt == null) ? now.minus(CATCH_UP) : lastRunAt.minus(lookback);
        Integer changed = transaction.execute(status -> {
            LocalDate yesterday = LocalDate.ofInstant(now, zone).minusDays(1);   // after-midnight trips
            int newSightings = sightings.mergeVehicleSightings(since)
                    + sightings.mergeAddedTripSightings(since, zone);
            // After the other sightings, so only trips still never seen are checked
            int arrived = sightings.mergeArrivalSightings(yesterday, since, now, arrival);
            int furtherAlong = sightings.mergeNextStops(since);
            FeedHealth feed = feedHealth.current(now);
            List<UnfinishedTrip> unfinished = trips.findUnfinished(yesterday, since);

            List<StatusChange> changes = new ArrayList<>();
            for (UnfinishedTrip trip : unfinished) {
                TripStatus newStatus = rules.decide(trip.facts(), feed, now);
                if (newStatus != trip.facts().currentStatus()) {
                    changes.add(new StatusChange(trip.serviceDate(), trip.tripId(), newStatus));
                }
            }
            trips.saveStatuses(changes, now);

            log.info("Decided {} trips in {} ms: {} changed {}; {} with new sightings, {} seen arriving, "
                            + "{} further along; feed healthy since {}",
                    unfinished.size(), millisSince(start), changes.size(), countByStatus(changes),
                    newSightings, arrived, furtherAlong, feed.healthySince());
            return changes.size();
        });
        lastRunAt = now;   // only reached if the transaction committed
        return changed;
    }

    // e.g. {DUE=3, TRACKED=12}, in enum order
    private static Map<TripStatus, Long> countByStatus(List<StatusChange> changes) {
        return changes.stream().collect(Collectors.groupingBy(
                StatusChange::status, () -> new EnumMap<>(TripStatus.class), Collectors.counting()));
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}