package com.hirokombe.ghostbus.gtfs;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GtfsCsvReaderTest {

    private final GtfsCsvReader reader = new GtfsCsvReader();

    // Reads CSV text from memory instead of a file
    private List<GtfsRow> read(String csv) {
        List<GtfsRow> rows = new ArrayList<>();
        reader.read("test.txt", new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), rows::add);
        return rows;
    }

    @Test
    void readsColumnsByHeaderName() {
        List<GtfsRow> rows = read("""
                stop_id,stop_name
                10047,WALLER / LAURIER E
                """);

        assertEquals(1, rows.size());
        assertEquals("10047", rows.getFirst().required("stop_id"));
        assertEquals("WALLER / LAURIER E", rows.getFirst().required("stop_name"));
    }

    @Test
    void ignoresAByteOrderMarkBeforeTheHeader() {
        List<GtfsRow> rows = read("\uFEFFstop_id\n10047\n");

        assertEquals("10047", rows.getFirst().required("stop_id"));
    }

    @Test
    void readsFrenchAccents() {
        List<GtfsRow> rows = read("""
                stop_name
                DU PORTAGE / DE L' HÔTEL-DE-VILLE
                """);

        assertEquals("DU PORTAGE / DE L' HÔTEL-DE-VILLE", rows.getFirst().required("stop_name"));
    }

    @Test
    void keepsCommasInsideQuotes() {
        List<GtfsRow> rows = read("""
                route_long_name
                "Waller, Bayshore"
                """);

        assertEquals("Waller, Bayshore", rows.getFirst().required("route_long_name"));
    }

    @Test
    void blankAndMissingColumnsAreNull() {
        GtfsRow row = read("""
                stop_id,stop_code
                10047,
                """).getFirst();

        assertNull(row.optional("stop_code"));      // in the header, but blank
        assertNull(row.optional("platform_code"));  // not in the header at all
    }

    @Test
    void requiredBlankValueNamesTheFileLineAndColumn() {
        List<GtfsRow> rows = read("""
                stop_id,stop_name
                10047,First
                ,Second
                """);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> rows.get(1).required("stop_id"));
        // Line 3 in an editor: the header is line 1
        assertEquals("test.txt line 3: stop_id is required", ex.getMessage());
    }

    @Test
    void convertsTypedValues() {
        GtfsRow row = read("""
                route_type,stop_lat,start_date,monday,arrival_time
                3,45.424434,20261120,1,25:30:00
                """).getFirst();

        assertEquals(3, row.requiredInt("route_type"));
        assertEquals(45.424434, row.optionalDouble("stop_lat"));
        assertEquals(LocalDate.of(2026, 11, 20), row.requiredDate("start_date"));
        assertTrue(row.requiredBoolean("monday"));
        assertEquals(91800, row.optionalTime("arrival_time"));
    }

    @Test
    void rejectsBooleansOtherThanZeroOrOne() {
        GtfsRow row = read("""
                monday
                yes
                """).getFirst();

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> row.requiredBoolean("monday"));
        assertTrue(ex.getMessage().contains("must be 0 or 1"), ex.getMessage());
    }
}