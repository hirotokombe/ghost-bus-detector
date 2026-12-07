package com.hirokombe.ghostbus.realtime;

// How many observation rows one clean-up deleted
public record DeletedRows(long vehicles,
                          long tripUpdates) {
}