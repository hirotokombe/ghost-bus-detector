package com.hirokombe.ghostbus.realtime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

// Downloads one OC Transpo realtime feed. HTTP error statuses are returned, not thrown, so they can be recorded.
@Component
public class RealtimeFeedClient {

    private static final String KEY_HEADER = "Ocp-Apim-Subscription-Key";

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final String apiKey;

    public RealtimeFeedClient(@Value("${ghostbus.realtime.api-key}") String apiKey) {
        this.apiKey = apiKey;
    }

    public FeedResponse fetch(String url) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("OCTRANSPO_API_KEY is not set");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header(KEY_HEADER, apiKey)
                .GET()
                .build();
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            return new FeedResponse(response.statusCode(), response.body());
        } catch (IOException e) {
            throw new UncheckedIOException("Error downloading " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while downloading " + url, e);
        }
    }
}