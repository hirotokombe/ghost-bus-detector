package com.hirokombe.ghostbus.gtfs.importer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

@Component
public class GtfsFeedDownloader {

    private static final Logger log = LoggerFactory.getLogger(GtfsFeedDownloader.class);

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public DownloadedFeed download(String url) {
        long start = System.nanoTime();
        Path zipFile = createTempFile();
        try {
            String sha256 = downloadTo(url, zipFile);
            log.info("Downloaded {} in {} ms, SHA-256 {}", url, (System.nanoTime() - start) / 1_000_000, sha256);
            return new DownloadedFeed(zipFile, sha256);
        } catch (RuntimeException e) {
            // Don't leave a half-downloaded file behind
            new DownloadedFeed(zipFile, null).close();
            throw e;
        }
    }

    private String downloadTo(String url, Path zipFile) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(2))
                .GET()
                .build();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            // Every byte copied to the file also passes through the digest
            try (InputStream body = new DigestInputStream(response.body(), digest)) {
                if (response.statusCode() != 200) {
                    throw new IllegalStateException("HTTP " + response.statusCode() + " from " + url);
                }
                Files.copy(body, zipFile, StandardCopyOption.REPLACE_EXISTING);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException e) {
            throw new UncheckedIOException("Error downloading " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while downloading " + url, e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static Path createTempFile() {
        try {
            return Files.createTempFile("gtfs-", ".zip");
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create a temporary file", e);
        }
    }
}