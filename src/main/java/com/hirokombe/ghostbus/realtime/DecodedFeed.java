package com.hirokombe.ghostbus.realtime;

import java.time.Instant;
import java.util.List;

// One decoded feed: when OC Transpo built it, and what it contained
public record DecodedFeed<T>(Instant feedTimestamp, List<T> observations) {
}