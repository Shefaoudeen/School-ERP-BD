package com.schoolerp.backend.records;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.security.AuthUser;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Publishes circulars that were written for a later day, when that day has come. */
@Component
class DueCirculars {
    private final Db db;
    private final RecordStore records;

    DueCirculars(Db db, RecordStore records) {
        this.db = db;
        this.records = records;
    }

    @Scheduled(initialDelay = 1, fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    void publish() {
        for (var c : db.raw("SELECT school_id, id, version, author FROM circular WHERE status = 'Scheduled' AND deleted = FALSE AND day <= ?", db.today())) {
            var office = new AuthUser(0L, ((Number) c.get("school_id")).longValue(), "", "", "administration", "administrator", (String) c.get("author"), "", null, null, false);
            records.write(office, List.of(new RecordStore.Change("circular", (String) c.get("id"), ((Number) c.get("version")).intValue(), Map.of("status", "Published"), false)), List.of(), null);
        }
    }
}
