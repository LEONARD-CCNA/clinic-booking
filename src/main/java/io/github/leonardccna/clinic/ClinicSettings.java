package io.github.leonardccna.clinic;

import java.time.Duration;
import java.time.ZoneId;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** The {@code clinic} section of application.yml. */
@ConfigurationProperties("clinic")
public record ClinicSettings(String name, ZoneId zone, Duration notice, int daysAhead, Duration changeUntil, int mostUpcomingPerPhone,
                             Duration remindBefore, Staff staff, boolean demo) {

    public record Staff(String username, String password) {}
}
