package com.hirokombe.ghostbus.gtfs.importer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ghostbus.gtfs.update-enabled", havingValue = "true")
public class GtfsScheduleJob {

    private static final Logger log = LoggerFactory.getLogger(GtfsScheduleJob.class);

    private final GtfsScheduleUpdater updater;
    private final FeedVersionRepository feedVersions;

    public GtfsScheduleJob(GtfsScheduleUpdater updater, FeedVersionRepository feedVersions) {
        this.updater = updater;
        this.feedVersions = feedVersions;
    }

    // Fixed delay: the next check starts a full interval after this one finishes, so checks never overlap
    @Scheduled(initialDelayString = "${ghostbus.gtfs.update-initial-delay}",
            fixedDelayString = "${ghostbus.gtfs.update-interval}")
    public void checkForNewSchedule() {
        try {
            // Checks never overlap, so a LOADING row here was left by an app that stopped mid-import
            int interrupted = feedVersions.failInterruptedImports();
            if (interrupted > 0) {
                log.warn("Marked {} interrupted import(s) as FAILED", interrupted);
            }
            updater.updateIfChanged()
                    .ifPresent(id -> log.info("New schedule imported as feed version {}", id));
        } catch (RuntimeException e) {
            // Keep the app running; the next check tries again
            log.error("Schedule update failed", e);
        }
    }
}