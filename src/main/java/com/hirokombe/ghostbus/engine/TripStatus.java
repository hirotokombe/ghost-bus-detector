package com.hirokombe.ghostbus.engine;

public enum TripStatus {
    SCHEDULED,  // planned; start time hasn't arrived yet
    DUE,        // start time passed; still inside the grace period
    TRACKED,    // seen in the live feed recently
    CANCELLED,  // the feed announced it's cancelled (final)
    MISSING,    // grace period passed, not seen yet; may still show up
    GHOST,      // end passed, never seen, feed healthy the whole time
    VANISHED,   // was tracked, then stopped reporting far from the last stop
    COMPLETED   // was tracked until it stopped reporting near the last stop (final)
}
