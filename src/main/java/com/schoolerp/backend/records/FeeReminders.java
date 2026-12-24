package com.schoolerp.backend.records;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.records.Alerts.Alert;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Tells parents once, some days before, that a bill is due. The setting "notification_rules" says how many days; 0 is never. */
@Component
public class FeeReminders {
    private static final Logger LOG = LoggerFactory.getLogger(FeeReminders.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    private static final int FROM_HOUR = 9; // a new day starts at midnight, but nobody wants to hear about fees then

    private final Db db;
    private final RecordStore records;
    private final ObjectMapper json;

    FeeReminders(Db db, RecordStore records, ObjectMapper json) {
        this.db = db;
        this.records = records;
        this.json = json;
    }

    @Scheduled(initialDelay = 2, fixedDelay = 30, timeUnit = TimeUnit.MINUTES)
    void remindByDay() { if (db.now().getHour() >= FROM_HOUR) remind(); }

    public void remind() {
        for (var s : db.raw("SELECT s.id, r.content FROM school s JOIN setting r ON r.school_id = s.id AND r.id = 'notification_rules' AND r.deleted = FALSE WHERE s.active = TRUE")) {
            try {
                remind(Db.id(s, "id"), json.readTree((String) s.get("content")).path("fee_days").asInt(0));
            } catch (RuntimeException e) {
                LOG.warn("Fee reminders of school {} were not sent: {}", s.get("id"), e.toString()); // the other schools still get theirs
            }
        }
        db.update("DELETE FROM sent_once WHERE sent_on < ?", db.today().minusDays(120));
    }

    private void remind(Long school, int days) {
        if (days <= 0) return;
        LocalDate today = db.today();
        List<Alert> alerts = new ArrayList<>();
        List<String> once = new ArrayList<>();
        // A bill made today was announced today
        for (var b : db.raw("SELECT i.id, i.student_id, i.due_on, i.items, i.discount, i.concession, i.paid, s.name FROM invoice i JOIN student s ON s.school_id = i.school_id AND s.id = i.student_id "
                + "WHERE i.school_id = ? AND i.deleted = FALSE AND s.deleted = FALSE AND s.status <> 'Left' AND i.due_on BETWEEN ? AND ? AND (i.day IS NULL OR i.day < ?) "
                + "AND NOT EXISTS (SELECT 1 FROM sent_once o WHERE o.school_id = i.school_id AND o.id = CONCAT('fee|', i.id))", school, today, today.plusDays(days), today)) {
            if (left(new Row((String) b.get("id"), b)).signum() <= 0) continue;
            alerts.add(new Alert("parent", List.of("*all"), (String) b.get("student_id"), "", "Fees for " + ((String) b.get("name")).split(" ")[0] + " are due on " + DAY.format((LocalDate) b.get("due_on")), "fees", "rupee", "School fees are due soon"));
            once.add("fee|" + b.get("id"));
        }
        if (!alerts.isEmpty()) records.tell(school, alerts, once);
    }

    private BigDecimal left(Row bill) {
        BigDecimal sum = BigDecimal.ZERO;
        if (bill.get("items") instanceof String items) for (JsonNode amount : json.readTree(items)) sum = sum.add(new BigDecimal(amount.asString("0")));
        return sum.subtract(bill.money("discount")).subtract(bill.money("concession")).subtract(bill.money("paid"));
    }
}
