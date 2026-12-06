package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.realtime.FeedPoll;

import java.time.Duration;
import java.time.Instant;

// The JSON of GET /api/feed/health
public record FeedHealthResponse(
        Instant checkedAt,
        boolean healthy,               // both feeds on time without a break; GHOST and VANISHED only then
        Instant healthySince,          // start of the current healthy stretch; null when unhealthy
        FeedStatus vehiclePositions,   // null if never downloaded
        FeedStatus tripUpdates) {

    // The newest successful download of one feed
    public record FeedStatus(
            Instant lastSuccessfulPollAt,  // when we downloaded it
            Instant builtAt,               // when OC Transpo built it (the feed's own timestamp)
            long ageSeconds,               // checkedAt minus builtAt
            int entityCount) {             // buses or trips in it

        static FeedStatus of(FeedPoll poll, Instant now) {
            return new FeedStatus(
                    poll.polledAt(),
                    poll.feedTimestamp(),
                    Duration.between(poll.feedTimestamp(), now).toSeconds(),
                    poll.entityCount());
        }
    }
}