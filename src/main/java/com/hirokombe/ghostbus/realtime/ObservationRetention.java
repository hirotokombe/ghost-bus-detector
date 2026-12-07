package com.hirokombe.ghostbus.realtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.function.IntSupplier;

// Deletes observation rows received before a cutoff, one short transaction per batch (no @Transactional on purpose)
@Component
public class ObservationRetention {

    private static final Logger log = LoggerFactory.getLogger(ObservationRetention.class);

    private final ObservationRepository observations;

    public ObservationRetention(ObservationRepository observations) {
        this.observations = observations;
    }

    public DeletedRows deleteOlderThan(Instant cutoff, int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1, was " + batchSize);
        }
        long start = System.nanoTime();
        long vehicles = deleteInBatches(() -> observations.deleteOldVehicles(cutoff, batchSize), batchSize);
        long tripUpdates = deleteInBatches(() -> observations.deleteOldTripUpdates(cutoff, batchSize), batchSize);
        log.info("Deleted {} vehicle rows and {} trip-update rows received before {} in {} ms",
                vehicles, tripUpdates, cutoff, (System.nanoTime() - start) / 1_000_000);
        return new DeletedRows(vehicles, tripUpdates);
    }

    // Calls deleteOneBatch until a batch deletes fewer rows than batchSize; returns the total deleted
    private static long deleteInBatches(IntSupplier deleteOneBatch, int batchSize) {
        long total = 0;
        int deleted;
        do {
            deleted = deleteOneBatch.getAsInt();   // one DELETE ... LIMIT batchSize, committed on its own
            total += deleted;
        } while (deleted == batchSize);            // a full batch means there may be more
        return total;
    }
}