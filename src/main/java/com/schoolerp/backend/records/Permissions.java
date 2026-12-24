package com.schoolerp.backend.records;

import com.schoolerp.backend.common.Db;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a school takes away from a role: the table on the Users page (setting "permissions": role -> a level for each module).
 * 0 is no access, 1 view, 2 edit. It can only narrow what Kinds allows. The names are the same as in positions.js.
 */
final class Permissions {
    private static final List<String> MODULES = List.of("Students", "Fees", "Exams", "Attendance", "Circulars", "Reports");
    private static final Map<String, String> ROLES = Map.of("principal:principal", "Principal", "principal:viceprincipal", "Vice-Principal", "teacher", "Teacher",
        "finance:accountant", "Accountant", "library", "Librarian", "admissions:frontoffice", "Front Office", "transport:manager", "Transport Manager");
    private static final Map<String, Set<String>> KINDS = Map.of(
        "Students", Set.of("student", "transfer_certificate", "record_request"),
        "Fees", Set.of("fee_head", "fee_category", "fee_rate", "fee_term", "fee_plan", "invoice", "receipt", "refund", "fee_concession"),
        "Exams", Set.of("exam", "exam_paper", "mark_sheet", "exam_result", "report_remark"),
        "Attendance", Set.of("attendance", "period_attendance"),
        "Circulars", Set.of("circular"));

    private final Who who;
    private final JsonNode table;

    Permissions(Who who, Db db) {
        this.who = who;
        table = db.raw("SELECT content FROM setting WHERE school_id = ? AND id = 'permissions' AND deleted = FALSE", who.user.schoolId()).stream().findFirst()
            .map(r -> JsonMapper.shared().readTree((String) r.get("content"))).orElse(null);
    }

    boolean canSee(String kind) { return level(kind) > 0; }
    boolean canChange(String kind) { return level(kind) > 1; }

    private int level(String kind) {
        var user = who.on(kind).user; // while the Principal has handed this over, the Principal's row counts
        String role = ROLES.getOrDefault(user.portal() + ":" + user.position(), ROLES.get(user.portal()));
        JsonNode levels = role == null || table == null ? null : table.get(role);
        if (levels == null) return 2;
        for (var m : KINDS.entrySet()) if (m.getValue().contains(kind)) return levels.path(MODULES.indexOf(m.getKey())).asInt(2);
        return 2;
    }
}
