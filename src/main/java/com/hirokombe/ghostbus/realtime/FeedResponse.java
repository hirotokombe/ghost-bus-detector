package com.hirokombe.ghostbus.realtime;

// What one download returned: the HTTP status (200 = OK) and the raw feed bytes
public record FeedResponse(int status, byte[] body) {
}