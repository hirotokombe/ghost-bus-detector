package com.hirokombe.ghostbus.gtfs.importer;

import com.hirokombe.ghostbus.gtfs.model.*;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyManager;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Component
public class GtfsScheduleWriter {

    private static final String INSERT_AGENCY = """
            INSERT INTO agency (agency_id, agency_name, agency_url, agency_timezone,
                    agency_lang, agency_phone, agency_fare_url, agency_email)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String INSERT_ROUTE = """
            INSERT INTO routes (route_id, agency_id, route_short_name, route_long_name,
                    route_desc, route_type, route_url, route_color, route_text_color,
                    route_sort_order, continuous_pickup, continuous_drop_off, network_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String INSERT_STOP = """
            INSERT INTO stops (stop_id, stop_code, stop_name, tts_stop_name, stop_desc,
                    stop_lat, stop_lon, zone_id, stop_url, location_type, parent_station,
                    stop_timezone, wheelchair_boarding, level_id, platform_code)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String INSERT_SERVICE = "INSERT INTO services (service_id) VALUES (?)";

    private static final String INSERT_CALENDAR = """
            INSERT INTO calendar (service_id, monday, tuesday, wednesday, thursday, friday,
                    saturday, sunday, start_date, end_date)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String INSERT_CALENDAR_DATE =
            "INSERT INTO calendar_dates (service_id, date, exception_type) VALUES (?, ?, ?)";

    private static final String INSERT_SHAPE_DEFINITION = "INSERT INTO shape_definitions (shape_id) VALUES (?)";

    private static final String INSERT_SHAPE = """
           INSERT INTO shapes (shape_id, shape_pt_lat, shape_pt_lon, shape_pt_sequence,
                   shape_dist_traveled)
           VALUES (?, ?, ?, ?, ?)
           """;

    private static final String INSERT_TRIP = """
            INSERT INTO trips (trip_id, route_id, service_id, trip_headsign, trip_short_name,
                direction_id, block_id, shape_id, wheelchair_accessible, bikes_allowed)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String COPY_STOP_TIMES = """
        COPY stop_times (trip_id, stop_sequence, stop_id, arrival_time_seconds, departure_time_seconds,
                stop_headsign, pickup_type, drop_off_type, shape_dist_traveled, timepoint)
        FROM STDIN WITH (FORMAT csv)
        """;

    private static final CSVFormat COPY_CSV = CSVFormat.DEFAULT.builder()
            .setRecordSeparator("\n")
            .setNullString("")
            .get();

    private final JdbcTemplate jdbcTemplate;

    public GtfsScheduleWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertAgency(GtfsAgency agency) {
        jdbcTemplate.update(INSERT_AGENCY,
                agency.agencyId(),
                agency.agencyName(),
                agency.agencyUrl(),
                agency.agencyTimezone(),
                agency.agencyLang(),
                agency.agencyPhone(),
                agency.agencyFareUrl(),
                agency.agencyEmail());
    }

    public void insertRoute(GtfsRoute route) {
        jdbcTemplate.update(INSERT_ROUTE,
                route.routeId(),
                route.agencyId(),
                route.routeShortName(),
                route.routeLongName(),
                route.routeDesc(),
                route.routeType(),
                route.routeUrl(),
                route.routeColor(),
                route.routeTextColor(),
                route.routeSortOrder(),
                route.continuousPickup(),
                route.continuousDropOff(),
                route.networkId());
    }

    public void insertStop(GtfsStop stop) {
        jdbcTemplate.update(INSERT_STOP,
                stop.stopId(),
                stop.stopCode(),
                stop.stopName(),
                stop.ttsStopName(),
                stop.stopDesc(),
                stop.stopLat(),
                stop.stopLon(),
                stop.zoneId(),
                stop.stopUrl(),
                stop.locationType(),
                stop.parentStation(),
                stop.stopTimezone(),
                stop.wheelchairBoarding(),
                stop.levelId(),
                stop.platformCode());
    }

    public int insertServices(List<GtfsCalendar> calendars, List<GtfsCalendarDate> calendarDates) {
        Set<String> serviceIds = new LinkedHashSet<>();

        for (GtfsCalendar calendar : calendars) {
            serviceIds.add(calendar.serviceId());
        }
        for (GtfsCalendarDate calendarDate : calendarDates) {
            serviceIds.add(calendarDate.serviceId());
        }
        for (String serviceId : serviceIds) {
            jdbcTemplate.update(INSERT_SERVICE, serviceId);
        }
        return serviceIds.size();
    }

    public void insertCalendar(GtfsCalendar calendar) {
        jdbcTemplate.update(INSERT_CALENDAR,
                calendar.serviceId(),
                calendar.monday(),
                calendar.tuesday(),
                calendar.wednesday(),
                calendar.thursday(),
                calendar.friday(),
                calendar.saturday(),
                calendar.sunday(),
                calendar.startDate(),
                calendar.endDate());
    }

    public void insertCalendarDate(GtfsCalendarDate calendarDate) {
        jdbcTemplate.update(INSERT_CALENDAR_DATE,
                calendarDate.serviceId(),
                calendarDate.date(),
                calendarDate.exceptionType());
    }

    public void insertShapeDefinition(String shapeId) {
        jdbcTemplate.update(INSERT_SHAPE_DEFINITION, shapeId);
    }

    public void insertShapes(List<GtfsShape> shapes) {
        List<Object[]> batch = new ArrayList<>();
        for (GtfsShape shape : shapes) {
            batch.add(new Object[] {
                    shape.shapeId(),
                    shape.shapePtLat(),
                    shape.shapePtLon(),
                    shape.shapePtSequence(),
                    shape.shapeDistTraveled()
            });
        }
        jdbcTemplate.batchUpdate(INSERT_SHAPE, batch);
    }

    public void insertTrips(List<GtfsTrip> trips) {
        List<Object[]> batch  = new ArrayList<>();
        for (GtfsTrip trip : trips) {
            batch.add(new Object[] {
                    trip.tripId(),
                    trip.routeId(),
                    trip.serviceId(),
                    trip.tripHeadsign(),
                    trip.tripShortName(),
                    trip.directionId(),
                    trip.blockId(),
                    trip.shapeId(),
                    trip.wheelchairAccessible(),
                    trip.bikesAllowed()
            });
        }
        jdbcTemplate.batchUpdate(INSERT_TRIP, batch);
    }

    public long copyStopTimes(List<GtfsStopTime> stopTimes) {
        StringWriter csv = new StringWriter();
        try (CSVPrinter printer = new CSVPrinter(csv, COPY_CSV)) {
            for (GtfsStopTime stopTime : stopTimes) {
                printer.printRecord(
                        stopTime.tripId(),
                        stopTime.stopSequence(),
                        stopTime.stopId(),
                        stopTime.arrivalTimeSeconds(),
                        stopTime.departureTimeSeconds(),
                        stopTime.stopHeadsign(),
                        stopTime.pickupType(),
                        stopTime.dropOffType(),
                        stopTime.shapeDistTraveled(),
                        stopTime.timepoint()
                );
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        // Send it with COPY on the transaction's own connection
        Long copied = jdbcTemplate.execute((ConnectionCallback<Long>) connection -> {
            CopyManager copyManager = connection.unwrap(PGConnection.class).getCopyAPI();
            try {
                return copyManager.copyIn(COPY_STOP_TIMES, new StringReader(csv.toString()));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        return copied;
    }
}
