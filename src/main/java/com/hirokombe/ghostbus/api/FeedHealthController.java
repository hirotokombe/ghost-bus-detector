package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.api.FeedHealthResponse.FeedStatus;
import com.hirokombe.ghostbus.engine.FeedHealth;
import com.hirokombe.ghostbus.realtime.FeedHealthService;
import com.hirokombe.ghostbus.realtime.FeedPollRepository;
import com.hirokombe.ghostbus.realtime.FeedType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;

import static com.hirokombe.ghostbus.realtime.FeedType.TRIP_UPDATES;
import static com.hirokombe.ghostbus.realtime.FeedType.VEHICLE_POSITIONS;

@RestController
@RequestMapping("/api/feed")
public class FeedHealthController {

    private final FeedHealthService feedHealth;
    private final FeedPollRepository polls;
    private final Clock clock;

    public FeedHealthController(FeedHealthService feedHealth, FeedPollRepository polls, Clock clock) {
        this.feedHealth = feedHealth;
        this.polls = polls;
        this.clock = clock;
    }

    @GetMapping("/health")
    public FeedHealthResponse health() {
        Instant now = clock.instant();
        FeedHealth health = feedHealth.current(now);
        return new FeedHealthResponse(
                now,
                health.healthySince() != null,
                health.healthySince(),
                latest(VEHICLE_POSITIONS, now),
                latest(TRIP_UPDATES, now));
    }

    // The newest successful download of one feed; null if there was none
    private FeedStatus latest(FeedType feedType, Instant now) {
        return polls.latestSuccess(feedType)
                .map(poll -> FeedStatus.of(poll, now))
                .orElse(null);
    }
}