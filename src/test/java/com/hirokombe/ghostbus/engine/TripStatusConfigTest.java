package com.hirokombe.ghostbus.engine;

import com.hirokombe.ghostbus.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"ghostbus.gtfs.update-enabled=false", "ghostbus.planner.enabled=false", "ghostbus.realtime.enabled=false", "ghostbus.runner.enabled=false", "ghostbus.retention.enabled=false"})
class TripStatusConfigTest {

    @Autowired
    private TripStatusLimits limits;

    @Autowired
    private TripStatusRules rules;

    @Test
    void limitsComeFromApplicationYaml() {
        assertEquals(Duration.ofMinutes(10), limits.gracePeriod());
        assertEquals(Duration.ofMinutes(15), limits.quietTime());
        assertEquals(3, limits.nearEndStops());
        assertNotNull(rules);   // Spring could build the rules from those limits
    }
}