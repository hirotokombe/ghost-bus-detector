package com.hirokombe.ghostbus.engine;

import java.time.Instant;

// One new feed: when OC Transpo built it, and when we first downloaded it
public record FeedSighting(Instant feedTimestamp,
                           Instant firstSeenAt) {
}