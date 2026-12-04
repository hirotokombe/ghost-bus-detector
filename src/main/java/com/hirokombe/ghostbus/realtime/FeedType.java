package com.hirokombe.ghostbus.realtime;

// Which realtime feed a poll was for; names match the feed_polls.feed_type CHECK
public enum FeedType {
    VEHICLE_POSITIONS,   // where each bus is
    TRIP_UPDATES         // predictions and cancellations per trip
}