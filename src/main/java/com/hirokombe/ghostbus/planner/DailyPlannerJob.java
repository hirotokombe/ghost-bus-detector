package com.hirokombe.ghostbus.planner;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

@Component
@ConditionalOnProperty(name = "ghostbus.planner.enabled", havingValue = "true")
public class DailyPlannerJob {

    private static final Logger log = LoggerFactory.getLogger(DailyPlannerJob.class);

    private final DailyPlanner planner;
    private final ZoneId zone;

    public DailyPlannerJob(DailyPlanner planner, @Value("${ghostbus.time-zone}") String timeZone) {
        this.planner = planner;
        this.zone = ZoneId.of(timeZone);
    }

    // Yesterday too: its trips after midnight (e.g. 25:10:00) are still running this morning
    @Scheduled(initialDelayString = "${ghostbus.planner.initial-delay}",
            fixedDelayString = "${ghostbus.planner.interval}")
    public void planYesterdayAndToday() {
        LocalDate today = LocalDate.now(zone);
        try {
            planner.planDay(today.minusDays(1));
            planner.planDay(today);
        } catch (RuntimeException e) {
            log.error("Daily planning failed", e);
        }
    }
}
