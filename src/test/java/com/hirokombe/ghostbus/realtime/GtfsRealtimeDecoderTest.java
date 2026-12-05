package com.hirokombe.ghostbus.realtime;

import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedHeader;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

// Uses the real snapshot saved on Dec 4, 2026 at 12:36 p.m.
class GtfsRealtimeDecoderTest {

    private final GtfsRealtimeDecoder decoder = new GtfsRealtimeDecoder();

    @Test
    void decodesEveryVehicleAndTheFeedTimestamp() throws IOException {
        DecodedFeed<VehicleObservation> feed = decoder.decodeVehiclePositions(read("vehicle-positions.pb"));

        assertEquals(328, feed.observations().size());
        assertEquals(Instant.parse("2026-12-04T17:36:11Z"), feed.feedTimestamp());
    }

    @Test
    void firstVehicleMatchesTheSnapshot() throws IOException {
        VehicleObservation bus = decoder.decodeVehiclePositions(read("vehicle-positions.pb")).observations().get(0);

        assertEquals(Instant.parse("2026-12-04T17:35:37Z"), bus.vehicleTimestamp());
        assertEquals("2548", bus.vehicleId());
        assertEquals("4097060", bus.tripId());
        assertEquals("48", bus.routeId());
        assertEquals(LocalDate.of(2026, 12, 4), bus.startDate());
        assertEquals(44400, bus.startTimeSeconds());              // 12:20:00
        assertEquals("SCHEDULED", bus.scheduleRelationship());
        assertEquals(45.3985, bus.latitude(), 0.0001);
        assertEquals(-75.6186, bus.longitude(), 0.0001);
        assertEquals(72.0f, bus.bearing());
        assertEquals(3.576f, bus.speedMps(), 0.001f);
        assertNull(bus.currentStopSequence());                    // not sent
        assertNull(bus.stopId());                                 // not sent
    }

    @Test
    void everyVehicleHasATripAndTodaysServiceDate() throws IOException {
        List<VehicleObservation> buses = decoder.decodeVehiclePositions(read("vehicle-positions.pb")).observations();

        assertTrue(buses.stream().allMatch(bus -> bus.tripId() != null));
        assertTrue(buses.stream().allMatch(bus -> LocalDate.of(2026, 12, 4).equals(bus.startDate())));
        assertTrue(buses.stream().allMatch(bus -> bus.currentStopSequence() == null));
    }

    @Test
    void recognisesAddedTrips() throws IOException {   // checks whether the old library knows "NEW"
        List<VehicleObservation> buses = decoder.decodeVehiclePositions(read("vehicle-positions.pb")).observations();

        long added = buses.stream().filter(bus -> "NEW".equals(bus.scheduleRelationship())).count();
        assertEquals(2, added);   // trips -468756948 (route 30) and -2090214176 (route 12)
    }

    @Test
    void malformedStartValuesBecomeNullInsteadOfFailing() {
        byte[] bytes = FeedMessage.newBuilder()
                .setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0"))
                .addEntity(FeedEntity.newBuilder()
                        .setId("1")
                        .setVehicle(VehiclePosition.newBuilder()
                                .setTrip(TripDescriptor.newBuilder()
                                        .setTripId("T1")
                                        .setStartTime("noon")            // not HH:MM:SS
                                        .setStartDate("2026-12-04"))))   // not YYYYMMDD
                .build()
                .toByteArray();

        VehicleObservation bus = decoder.decodeVehiclePositions(bytes).observations().get(0);

        assertEquals("T1", bus.tripId());
        assertNull(bus.startTimeSeconds());
        assertNull(bus.startDate());
        assertNull(bus.latitude());   // no position sent
    }

    @Test
    void rejectsBytesThatAreNotAFeed() {
        byte[] notAFeed = "not a feed".getBytes(StandardCharsets.UTF_8);

        assertThrows(IllegalArgumentException.class, () -> decoder.decodeVehiclePositions(notAFeed));
    }

    // TRIP UPDATES

    @Test
    void decodesEveryTripUpdateAndTheFeedTimestamp() throws IOException {
        DecodedFeed<TripUpdateObservation> feed = decoder.decodeTripUpdates(read("trip-updates.pb"));

        assertEquals(582, feed.observations().size());
        assertEquals(Instant.parse("2026-12-04T17:36:51Z"), feed.feedTimestamp());
    }

    @Test
    void cancelledTripMatchesTheSnapshot() throws IOException {
        TripUpdateObservation trip = decoder.decodeTripUpdates(read("trip-updates.pb")).observations().get(0);

        assertEquals("5588060", trip.tripId());
        assertEquals("785", trip.routeId());
        assertEquals(LocalDate.of(2026, 12, 4), trip.startDate());
        assertEquals(29700, trip.startTimeSeconds());              // 08:15:00
        assertEquals("CANCELED", trip.scheduleRelationship());
        assertNull(trip.vehicleId());                              // no bus for a cancelled trip
        assertNull(trip.nextStopSequence());                       // no stop predictions
        assertEquals(Instant.parse("2026-12-04T17:36:51Z"), trip.updateTimestamp());
    }

    @Test
    void runningTripNamesItsBus() throws IOException {
        TripUpdateObservation trip = decoder.decodeTripUpdates(read("trip-updates.pb")).observations().get(1);

        assertEquals("6706060", trip.tripId());
        assertEquals("7", trip.routeId());
        assertEquals(43560, trip.startTimeSeconds());              // 12:06:00
        assertEquals("SCHEDULED", trip.scheduleRelationship());
        assertEquals("6540", trip.vehicleId());
        assertEquals(33, trip.nextStopSequence());                 // first prediction: 33, 34, 35, ...
        assertEquals(Instant.parse("2026-12-04T17:36:36Z"), trip.updateTimestamp());
    }

    @Test
    void countsCancelledAndAddedTrips() throws IOException {
        List<TripUpdateObservation> trips = decoder.decodeTripUpdates(read("trip-updates.pb")).observations();

        Map<String, Long> byRelationship = trips.stream()
                .collect(Collectors.groupingBy(TripUpdateObservation::scheduleRelationship, Collectors.counting()));
        assertEquals(Map.of("SCHEDULED", 533L, "CANCELED", 43L, "NEW", 6L), byRelationship);
    }

    @Test
    void mostTripsNameABus() throws IOException {
        List<TripUpdateObservation> trips = decoder.decodeTripUpdates(read("trip-updates.pb")).observations();

        assertEquals(491, trips.stream().filter(trip -> trip.vehicleId() != null).count());
    }

    // NEXT STOP

    @Test
    void everyTripWithPredictionsHasANextStop() throws IOException {
        List<TripUpdateObservation> trips = decoder.decodeTripUpdates(read("trip-updates.pb")).observations();

        assertEquals(539, trips.stream().filter(trip -> trip.nextStopSequence() != null).count());
        assertTrue(trips.stream()
                .filter(trip -> "CANCELED".equals(trip.scheduleRelationship()))
                .allMatch(trip -> trip.nextStopSequence() == null));
    }

    @Test
    void everyBusWithATripUpdateHasANextStop() throws IOException {
        Set<String> busTrips = decoder.decodeVehiclePositions(read("vehicle-positions.pb")).observations().stream()
                .map(VehicleObservation::tripId)
                .collect(Collectors.toSet());

        List<TripUpdateObservation> busTripUpdates = decoder.decodeTripUpdates(read("trip-updates.pb"))
                .observations().stream()
                .filter(trip -> busTrips.contains(trip.tripId()))
                .toList();

        assertEquals(252, busTripUpdates.size());   // the other 76 of the 328 buses have no trip update
        assertTrue(busTripUpdates.stream().allMatch(trip -> trip.nextStopSequence() != null));
    }

    @Test
    void predictionsWithoutAStopSequenceGiveNoNextStop() {
        byte[] bytes = FeedMessage.newBuilder()
                .setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("2.0"))
                .addEntity(FeedEntity.newBuilder()
                        .setId("1")
                        .setTripUpdate(TripUpdate.newBuilder()
                                .setTrip(TripDescriptor.newBuilder().setTripId("T1"))
                                .addStopTimeUpdate(TripUpdate.StopTimeUpdate.newBuilder()
                                        .setStopId("10047"))))   // stop_id only, no stop_sequence
                .build()
                .toByteArray();

        TripUpdateObservation trip = decoder.decodeTripUpdates(bytes).observations().get(0);

        assertEquals("T1", trip.tripId());
        assertNull(trip.nextStopSequence());
    }

    private static byte[] read(String fileName) throws IOException {
        try (InputStream in = GtfsRealtimeDecoderTest.class.getResourceAsStream("/gtfsrt/" + fileName)) {
            return in.readAllBytes();
        }
    }
}