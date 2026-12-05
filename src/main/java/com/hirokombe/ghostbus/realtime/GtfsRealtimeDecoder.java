package com.hirokombe.ghostbus.realtime;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.Position;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.hirokombe.ghostbus.gtfs.GtfsTime;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

// Turns raw GTFS-Realtime bytes into our own records. Odd values become null; a vehicle is never dropped for them.
@Component
public class GtfsRealtimeDecoder {

    public DecodedFeed<VehicleObservation> decodeVehiclePositions(byte[] bytes) {
        FeedMessage feed = parse(bytes);
        List<VehicleObservation> vehicles = new ArrayList<>();
        for (FeedEntity entity : feed.getEntityList()) {
            if (entity.hasVehicle()) {
                vehicles.add(toObservation(entity.getVehicle()));
            }
        }
        return new DecodedFeed<>(feedTimestamp(feed), vehicles);
    }

    public DecodedFeed<TripUpdateObservation> decodeTripUpdates(byte[] bytes) {
        FeedMessage feed = parse(bytes);
        List<TripUpdateObservation> updates = new ArrayList<>();
        for (FeedEntity entity : feed.getEntityList()) {
            if (entity.hasTripUpdate()) {
                updates.add(toObservation(entity.getTripUpdate()));
            }
        }
        return new DecodedFeed<>(feedTimestamp(feed), updates);
    }

    private static TripUpdateObservation toObservation(TripUpdate update) {
        TripDescriptor trip = update.getTrip();
        return new TripUpdateObservation(
                orNull(update.hasTimestamp(), Instant.ofEpochSecond(update.getTimestamp())),
                orNull(trip.hasTripId(), trip.getTripId()),
                orNull(trip.hasRouteId(), trip.getRouteId()),
                startDate(trip),
                startTimeSeconds(trip),
                orNull(trip.hasScheduleRelationship(), trip.getScheduleRelationship().name()),
                orNull(update.getVehicle().hasId(), update.getVehicle().getId()),
                nextStopSequence(update));                                        // new
    }

    // stop_sequence of the first stop prediction = the stop the bus is at or heading to; null if none
    private static Integer nextStopSequence(TripUpdate update) {
        for (TripUpdate.StopTimeUpdate stop : update.getStopTimeUpdateList()) {
            if (stop.hasStopSequence()) {
                return stop.getStopSequence();
            }
        }
        return null;
    }

    private static VehicleObservation toObservation(VehiclePosition vehicle) {
        TripDescriptor trip = vehicle.getTrip();
        Position position = vehicle.getPosition();
        return new VehicleObservation(
                orNull(vehicle.hasTimestamp(), Instant.ofEpochSecond(vehicle.getTimestamp())),
                orNull(vehicle.getVehicle().hasId(), vehicle.getVehicle().getId()),
                orNull(trip.hasTripId(), trip.getTripId()),
                orNull(trip.hasRouteId(), trip.getRouteId()),
                startDate(trip),
                startTimeSeconds(trip),
                orNull(trip.hasScheduleRelationship(), trip.getScheduleRelationship().name()),
                orNull(vehicle.hasPosition(), (double) position.getLatitude()),
                orNull(vehicle.hasPosition(), (double) position.getLongitude()),
                orNull(position.hasBearing(), position.getBearing()),
                orNull(position.hasSpeed(), position.getSpeed()),
                orNull(vehicle.hasCurrentStopSequence(), vehicle.getCurrentStopSequence()),
                orNull(vehicle.hasStopId(), vehicle.getStopId()));
    }

    private static FeedMessage parse(byte[] bytes) {
        try {
            return FeedMessage.parseFrom(bytes);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalArgumentException("Not a GTFS-Realtime feed", e);
        }
    }

    private static Instant feedTimestamp(FeedMessage feed) {
        return orNull(feed.getHeader().hasTimestamp(), Instant.ofEpochSecond(feed.getHeader().getTimestamp()));
    }

    // "20261204" -> 2026-12-04; missing or malformed -> null
    private static LocalDate startDate(TripDescriptor trip) {
        if (!trip.hasStartDate()) {
            return null;
        }
        try {
            return LocalDate.parse(trip.getStartDate(), DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    // "12:20:00" -> 44400; missing or malformed -> null
    private static Integer startTimeSeconds(TripDescriptor trip) {
        if (!trip.hasStartTime()) {
            return null;
        }
        try {
            return GtfsTime.toSeconds(trip.getStartTime());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // The value if the feed sent it, otherwise null
    private static <T> T orNull(boolean present, T value) {
        return present ? value : null;
    }
}