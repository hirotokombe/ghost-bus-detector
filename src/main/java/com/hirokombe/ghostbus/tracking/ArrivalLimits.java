package com.hirokombe.ghostbus.tracking;

import java.time.Duration;

// When a bus named for a never-seen trip counts as having run it
public record ArrivalLimits(Duration afterEnd,    // how long after the scheduled end the bus may still arrive
                            double radiusKm,      // how close to the trip's last stop counts as arrived
                            double minKmAway) {   // how far away the bus must have been before arriving
}