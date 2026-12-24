package com.schoolerp.backend.web;

import com.schoolerp.backend.common.Db;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
class HealthController {
    private final Db db;

    HealthController(Db db) { this.db = db; }

    /** UP only when the database answers, so a host can restart or alert on it. */
    @GetMapping("/api/health")
    ResponseEntity<Map<String, String>> health() {
        try {
            db.count("SELECT 1");
            return ResponseEntity.ok(Map.of("status", "UP"));
        } catch (DataAccessException e) {
            return ResponseEntity.status(503).body(Map.of("status", "DOWN"));
        }
    }
}
