package com.hirokombe.ghostbus.gtfs.importer;

import java.time.Instant;

// The schedule loaded right now, and when it became active
public record ActiveFeedVersion(long id, Instant activatedAt) {
}