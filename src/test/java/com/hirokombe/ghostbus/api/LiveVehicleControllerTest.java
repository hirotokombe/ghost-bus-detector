package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.TripStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@WebMvcTest(LiveVehicleController.class)
class LiveVehicleControllerTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private LiveVehicleRepository vehicles;

    @Test
    void busesComeBackAsGeoJson() {
        when(vehicles.findNewest()).thenReturn(List.of(new LiveVehicle("2548", "4097060", "48", "Elmvale",
                TripStatus.TRACKED, 45.3985, -75.6186, 90.0f, 8.3f,
                Instant.parse("2026-12-04T17:35:55Z"), Instant.parse("2026-12-04T17:36:20Z"))));

        assertThat(mvc.get().uri("/api/vehicles/live"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {
                          "type": "FeatureCollection",
                          "receivedAt": "2026-12-04T17:36:20Z",
                          "features": [{
                            "type": "Feature",
                            "geometry": {"type": "Point", "coordinates": [-75.6186, 45.3985]},
                            "properties": {"vehicleId": "2548", "route": "48", "status": "TRACKED"}
                          }]
                        }
                        """);
    }

    @Test
    void noBusesYetGiveAnEmptyCollection() {
        when(vehicles.findNewest()).thenReturn(List.of());

        assertThat(mvc.get().uri("/api/vehicles/live"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"type": "FeatureCollection", "receivedAt": null, "features": []}
                        """);
    }
}