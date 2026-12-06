package com.hirokombe.ghostbus;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;

@WebMvcTest(useDefaultFilters = false)
class MapPageTest {

    @Autowired
    private MockMvcTester mvc;

    @Test
    void servesThePageWithTheNoteAndLeaflet() {
        assertThat(mvc.get().uri("/index.html"))
                .hasStatusOk()
                .hasContentTypeCompatibleWith(MediaType.TEXT_HTML)
                .bodyText()
                .contains("not affiliated with OC Transpo",
                        "leaflet@1.9.4/dist/leaflet.js",
                        "map.js");
    }

    @Test
    void usesOpenStreetMapTilesWithAttribution() {
        assertThat(mvc.get().uri("/map.js"))
                .hasStatusOk()
                .bodyText()
                .contains("https://tile.openstreetmap.org/{z}/{x}/{y}.png",
                        "https://www.openstreetmap.org/copyright");
    }

    @Test
    void homePageIsTheMap() {
        assertThat(mvc.get().uri("/").accept(MediaType.TEXT_HTML))
                .hasForwardedUrl("index.html");
    }
}