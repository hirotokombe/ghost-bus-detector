package com.hirokombe.ghostbus.realtime;

import java.time.Instant;

// One download attempt, as saved in feed_polls
public record FeedPoll(
        FeedType feedType,
        Instant polledAt,          // also the received_at of the rows this poll saved
        boolean success,
        Integer httpStatus,        // null when nothing answered (timeout, no connection)
        Instant feedTimestamp,     // when OC Transpo built the feed; null on failure
        Integer entityCount,       // vehicles or trips in the feed; null on failure
        String errorMessage) {     // null on success

    public static FeedPoll succeeded(FeedType feedType, Instant polledAt, Instant feedTimestamp, int entityCount) {
        return new FeedPoll(feedType, polledAt, true, 200, feedTimestamp, entityCount, null);
    }

    public static FeedPoll failed(FeedType feedType, Instant polledAt, Integer httpStatus, String errorMessage) {
        return new FeedPoll(feedType, polledAt, false, httpStatus, null, null, errorMessage);
    }
}