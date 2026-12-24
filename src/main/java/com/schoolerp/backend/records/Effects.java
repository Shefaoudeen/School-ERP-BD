package com.schoolerp.backend.records;

import com.schoolerp.backend.common.Db;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** What a decision changes in records that the person who decides cannot write themselves. */
@Component
class Effects {
    private final Db db;

    Effects(Db db) { this.db = db; }

    void after(Who w, long seq, String kind, Row before, Row now) {
        switch (kind) {
            // The Principal allows a concession: it comes off the bill. In the finance portal the page does this itself.
            case "fee_concession" -> {
                if (w.user.portal().equals("principal") && Row.becomes(before, now, "status", "Approved") && now.get("invoice_id") != null)
                    change(w, seq, "invoice", now.text("invoice_id"), "concession = concession + ?", now.money("given").signum() > 0 ? now.money("given") : now.money("amount"));
            }
            // The papers of an application follow the child into the student list
            case "application" -> {
                if (Row.becomes(before, now, "status", "Enrolled") && !now.text("doc_files").isEmpty() && !now.text("admission_no").isEmpty())
                    db.update("UPDATE student SET doc_files = ? WHERE school_id = ? AND admission_no = ? AND doc_files IS NULL AND seq = ?", now.text("doc_files"), w.user.schoolId(), now.text("admission_no"), seq);
            }
            // Someone who has left can no longer sign in
            case "student", "staff" -> {
                if (Row.becomes(before, now, "status", "Left")) {
                    db.update("UPDATE user_account SET active = FALSE WHERE school_id = ? AND " + kind + "_id = ?", w.user.schoolId(), now.id());
                    db.update("DELETE FROM auth_token WHERE user_id IN (SELECT id FROM user_account WHERE school_id = ? AND " + kind + "_id = ?)", w.user.schoolId(), now.id());
                }
            }
            // A new school year: chapters, remarks and what was sent start again
            case "setting" -> {
                if (before == null || !now.id().equals("school") || year(before).equals(year(now))) break;
                Long school = w.user.schoolId();
                db.update("UPDATE chapter_progress SET done = 0, version = version + 1, seq = ? WHERE school_id = ?", seq, school);
                db.update("UPDATE school_class SET remarks_sent = '', version = version + 1, seq = ? WHERE school_id = ?", seq, school);
                db.update("UPDATE report_remark SET text = '', version = version + 1, seq = ? WHERE school_id = ?", seq, school);
            }
            default -> { }
        }
    }

    private static String year(Row setting) { return tools.jackson.databind.json.JsonMapper.shared().readTree(setting.text("content")).path("year").path("session").asString(""); }

    private void change(Who w, long seq, String table, String id, String set, Object... values) {
        List<Object> p = new ArrayList<>(List.of(values));
        p.addAll(List.of(seq, db.now(), w.user.schoolId(), id));
        db.update("UPDATE " + table + " SET " + set + ", version = version + 1, seq = ?, updated_at = ? WHERE school_id = ? AND id = ?", p.toArray());
    }
}
