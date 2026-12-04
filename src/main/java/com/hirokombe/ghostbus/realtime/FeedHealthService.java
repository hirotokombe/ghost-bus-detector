package com.hirokombe.ghostbus.realtime;

import com.hirokombe.ghostbus.engine.FeedHealth;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

import static com.hirokombe.ghostbus.realtime.FeedType.TRIP_UPDATES;
import static com.hirokombe.ghostbus.realtime.FeedType.VEHICLE_POSITIONS;

// Since when both realtime feeds have been healthy, worked out from feed_polls
@Service
public class FeedHealthService {

    // Far enough back for any trip still being judged; an earlier stretch start only makes "since" later (safer)
    private static final Duration LOOKBACK = Duration.ofHours(12);

    private final FeedPollRepository polls;
    private final Duration maxFeedAge;

    public FeedHealthService(FeedPollRepository polls,
                             @Value("${ghostbus.realtime.max-feed-age}") Duration maxFeedAge) {
        this.polls = polls;
        this.maxFeedAge = maxFeedAge;
    }

    public FeedHealth current(Instant now) {
        Instant since = now.minus(LOOKBACK);
        FeedHealth vehicles = FeedHealth.fromSightings(polls.sightingsSince(VEHICLE_POSITIONS, since), now, maxFeedAge);
        FeedHealth tripUpdates = FeedHealth.fromSightings(polls.sightingsSince(TRIP_UPDATES, since), now, maxFeedAge);
        return FeedHealth.both(vehicles, tripUpdates);
    }
}