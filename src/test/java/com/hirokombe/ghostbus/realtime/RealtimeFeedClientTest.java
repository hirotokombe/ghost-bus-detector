package com.hirokombe.ghostbus.realtime;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

// Runs against a fake OC Transpo on localhost: no internet, no real key
class RealtimeFeedClientTest {

    private HttpServer fakeOcTranspo;
    private final AtomicReference<String> receivedKey = new AtomicReference<>();

    @BeforeEach
    void startFakeOcTranspo() throws IOException {
        fakeOcTranspo = HttpServer.create(new InetSocketAddress("localhost", 0), 0);   // port 0 = any free port
        fakeOcTranspo.createContext("/VehiclePositions", exchange -> {
            receivedKey.set(exchange.getRequestHeaders().getFirst("Ocp-Apim-Subscription-Key"));
            byte[] body = read("vehicle-positions.pb");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeOcTranspo.createContext("/Unauthorized", exchange -> {
            exchange.sendResponseHeaders(401, -1);   // -1 = no body
            exchange.close();
        });
        fakeOcTranspo.start();
    }

    @AfterEach
    void stopFakeOcTranspo() {
        fakeOcTranspo.stop(0);
    }

    @Test
    void sendsTheKeyAndReturnsTheFeedBytes() {
        FeedResponse response = new RealtimeFeedClient("test-key").fetch(url("/VehiclePositions"));

        assertEquals(200, response.status());
        assertEquals(27037, response.body().length);     // the saved snapshot, byte for byte
        assertEquals("test-key", receivedKey.get());     // the header arrived
    }

    @Test
    void returnsAnErrorStatusInsteadOfThrowing() {
        FeedResponse response = new RealtimeFeedClient("wrong-key").fetch(url("/Unauthorized"));

        assertEquals(401, response.status());
        assertEquals(0, response.body().length);
    }

    @Test
    void throwsWhenNothingAnswers() {
        // Port 1 has no server, so the connection is refused (can take ~2 s on Windows)
        assertThrows(UncheckedIOException.class,
                () -> new RealtimeFeedClient("test-key").fetch("http://localhost:1/VehiclePositions"));
    }

    @Test
    void refusesToCallWithoutAKey() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new RealtimeFeedClient("").fetch(url("/VehiclePositions")));

        assertEquals("OCTRANSPO_API_KEY is not set", e.getMessage());
        assertNull(receivedKey.get());                   // nothing was sent
    }

    private String url(String path) {
        return "http://localhost:" + fakeOcTranspo.getAddress().getPort() + path;
    }

    private static byte[] read(String fileName) throws IOException {
        try (InputStream in = RealtimeFeedClientTest.class.getResourceAsStream("/gtfsrt/" + fileName)) {
            return in.readAllBytes();
        }
    }
}