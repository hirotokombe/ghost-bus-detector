package com.hirokombe.ghostbus.realtime;

import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.*;

// Checks that the library reads the feed snapshot saved on Dec 4, 2026 at 12:36 p.m.
class RealtimeFeedFilesTest {

    @Test
    void vehiclePositionsSnapshotHas328Vehicles() throws IOException {
        FeedMessage feed = read("vehicle-positions.pb");

        assertEquals(328, feed.getEntityCount());
        VehiclePosition first = feed.getEntity(0).getVehicle();
        assertEquals("4097060", first.getTrip().getTripId());
        assertEquals("48", first.getTrip().getRouteId());
        assertEquals("20261204", first.getTrip().getStartDate());
        assertEquals("2548", first.getVehicle().getId());
        assertFalse(first.hasCurrentStopSequence());   // OC Transpo doesn't send it
    }

    @Test
    void tripUpdatesSnapshotHas43Cancellations() throws IOException {
        FeedMessage feed = read("trip-updates.pb");

        assertEquals(582, feed.getEntityCount());
        long cancelled = feed.getEntityList().stream()
                .filter(FeedEntity::hasTripUpdate)
                .filter(e -> e.getTripUpdate().getTrip().getScheduleRelationship()
                        == TripDescriptor.ScheduleRelationship.CANCELED)
                .count();
        assertEquals(43, cancelled);
    }

    // Reads a file from src/test/resources/gtfsrt/
    private static FeedMessage read(String fileName) throws IOException {
        try (InputStream in = RealtimeFeedFilesTest.class.getResourceAsStream("/gtfsrt/" + fileName)) {
            return FeedMessage.parseFrom(in);
        }
    }
}