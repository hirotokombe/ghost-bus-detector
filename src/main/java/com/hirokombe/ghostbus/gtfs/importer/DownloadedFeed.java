package com.hirokombe.ghostbus.gtfs.importer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** A downloaded GTFS zip in a temporary file, and its SHA-256. Closing it deletes the file. */
public record DownloadedFeed(Path zipFile, String sha256) implements AutoCloseable {

    @Override
    public void close() {
        try {
            Files.deleteIfExists(zipFile);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not delete " + zipFile, e);
        }
    }
}