package com.schoolerp.backend.records;

import com.schoolerp.backend.security.AuthUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** The records of the signed-in person's school. */
@RestController
@RequestMapping("/api/v1/records")
@PreAuthorize("!hasRole('platform')")
class RecordController {
    record Save(List<RecordStore.Change> changes, List<RecordStore.Notice> notices, RecordStore.Log log) { }

    private final RecordStore store;

    RecordController(RecordStore store) { this.store = store; }

    @GetMapping
    Map<String, Object> read(@AuthenticationPrincipal AuthUser user, @RequestParam(defaultValue = "0") long since) { return store.read(user, since); }

    @PostMapping
    Map<String, Object> save(@AuthenticationPrincipal AuthUser user, @RequestBody Save b) {
        return store.write(user, b.changes() == null ? List.of() : b.changes(), b.notices() == null ? List.of() : b.notices(), b.log());
    }
}
