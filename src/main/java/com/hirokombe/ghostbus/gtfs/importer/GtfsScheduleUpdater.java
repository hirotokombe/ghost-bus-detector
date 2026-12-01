package com.hirokombe.ghostbus.gtfs.importer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.util.Optional;

@Component
public class GtfsScheduleUpdater {

    private static final Logger log = LoggerFactory.getLogger(GtfsScheduleUpdater.class);

    private final GtfsFeedDownloader downloader;
    private final GtfsScheduleImporter importer;
    private final FeedVersionRepository feedVersions;
    private final String scheduleUrl;

    public GtfsScheduleUpdater(GtfsFeedDownloader downloader,
                               GtfsScheduleImporter importer,
                               FeedVersionRepository feedVersions,
                               @Value("${ghostbus.gtfs.schedule-url}") String scheduleUrl) {
        this.downloader = downloader;
        this.importer = importer;
        this.feedVersions = feedVersions;
        this.scheduleUrl = scheduleUrl;
    }

    public Optional<Long> updateIfChanged() {
        try (DownloadedFeed feed = downloader.download(scheduleUrl)) {
            Optional<String> activeSha256 = feedVersions.findActiveZipSha256();
            if (activeSha256.isPresent() && activeSha256.get().equals(feed.sha256())) {
                log.info("Schedule unchanged (SHA-256 {}), import skipped", feed.sha256());
                return Optional.empty();
            }
            // Read the GTFS files straight out of the zip, without unzipping to disk
            try (FileSystem zip = FileSystems.newFileSystem(feed.zipFile())) {
                return Optional.of(importer.importFrom(zip.getPath("/"), scheduleUrl, feed.sha256()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Error reading the downloaded zip", e);
        }
    }
}