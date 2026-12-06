package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LiveVehiclesResponseTest {

    private static final Instant RECEIVED = Instant.parse("2026-12-04T17:36:20Z");

    // Bus 2548 on route 48, from the Dec 4 snapshot
    private static final LiveVehicle BUS_2548 = new LiveVehicle("2548", "4097060", "48", "Elmvale",
            TripStatus.TRACKED, 45.3985, -75.6186, 90.0f, 8.3f, Instant.parse("2026-12-04T17:35:55Z"), RECEIVED);

    @Test
    void coordinatesAreLongitudeThenLatitude() {
        LiveVehiclesResponse.Point point = LiveVehiclesResponse.from(List.of(BUS_2548)).features().get(0).geometry();

        assertEquals(List.of(-75.6186, 45.3985), point.coordinates());   // swapped = Antarctica
    }

    @Test
    void typesAreTheOnesGeoJsonExpects() {
        LiveVehiclesResponse response = LiveVehiclesResponse.from(List.of(BUS_2548));

        assertEquals("FeatureCollection", response.type());
        assertEquals("Feature", response.features().get(0).type());
        assertEquals("Point", response.features().get(0).geometry().type());
        assertEquals("48", response.features().get(0).properties().route());
        assertEquals(RECEIVED, response.receivedAt());
    }

    @Test
    void noBusesGiveAnEmptyCollection() {
        LiveVehiclesResponse response = LiveVehiclesResponse.from(List.of());

        assertEquals("FeatureCollection", response.type());
        assertTrue(response.features().isEmpty());
        assertNull(response.receivedAt());
    }
}