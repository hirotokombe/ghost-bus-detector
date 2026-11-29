package com.hirokombe.ghostbus.gtfs.model;

import com.hirokombe.ghostbus.gtfs.GtfsRow;

import java.time.LocalDate;

public record GtfsFeedInfo(String feedPublisherName,
                           String feedPublisherUrl,
                           String feedLang,
                           String defaultLang,
                           LocalDate feedStartDate,
                           LocalDate feedEndDate,
                           String feedVersion,
                           String feedContactEmail,
                           String feedContactUrl) {

    public static GtfsFeedInfo from(GtfsRow row) {
        return new GtfsFeedInfo(
                row.required("feed_publisher_name"),
                row.required("feed_publisher_url"),
                row.required("feed_lang"),
                row.optional("default_lang"),
                row.optionalDate("feed_start_date"),
                row.optionalDate("feed_end_date"),
                row.optional("feed_version"),
                row.optional("feed_contact_email"),
                row.optional("feed_contact_url")
        );
    }
}