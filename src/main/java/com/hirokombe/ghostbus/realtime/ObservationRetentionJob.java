package com.hirokombe.ghostbus.realtime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

// Every night: deletes observations older than ghostbus.retention.keep
@Component
@ConditionalOnProperty(name = "ghostbus.retention.enabled", havingValue = "true")
public class ObservationRetentionJob {

    // The runner reads back up to 12 h after a restart; keep at least a day
    private static final Duration MIN_KEEP = Duration.ofDays(1);

    private final ObservationRetention retention;
    private final Clock clock;
    private final Duration keep;
    private final int batchSize;

    public ObservationRetentionJob(ObservationRetention retention,
                                   Clock clock,
                                   @Value("${ghostbus.retention.keep}") Duration keep,
                                   @Value("${ghostbus.retention.batch-size}") int batchSize) {
        if (keep.compareTo(MIN_KEEP) < 0) {
            throw new IllegalStateException("ghostbus.retention.keep must be at least " + MIN_KEEP + ", was " + keep);
        }
        this.retention = retention;
        this.clock = clock;
        this.keep = keep;
        this.batchSize = batchSize;
    }

    @Scheduled(cron = "${ghostbus.retention.cron}", zone = "${ghostbus.time-zone}")
    public void deleteOldObservations() {
        retention.deleteOlderThan(clock.instant().minus(keep), batchSize);
    }
}