package com.schoolerp.backend.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
@EnableScheduling
class AppConfig {
    /** "Today" for attendance, fees and loans follows the school's time zone, not the server's. */
    @Bean
    Clock clock(@Value("${schoolerp.zone:Asia/Kolkata}") String zone) { return Clock.system(ZoneId.of(zone)); }
}
