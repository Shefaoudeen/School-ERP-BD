package com.schoolerp.backend.records;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.error.ApiException;
import com.schoolerp.backend.push.PhoneNews;
import com.schoolerp.backend.records.Alerts.Alert;
import com.schoolerp.backend.security.AuthUser;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.util.RawValue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Reads and writes every kind of record. What a person may see or change is written in Kinds.
 * All writes of one school happen one after another, so numbers, stock and balances cannot be overwritten by mistake.
 */
@Service
public class RecordStore {
    record Change(String kind, String id, Integer version, Map<String, Object> set, Boolean delete) {
        Change { delete = Boolean.TRUE.equals(delete); }
    }
    record Notice(List<String> audience, String text, String page, String icon) { }
    record Log(String text, String time) { }
    private record Todo(Kind kind, Change change, Row before, Row after) { }

    private static final int MAX_CHANGES = 2000;
    /** Where a child is right now does not wait until morning. */
    private static final Set<String> URGENT = Set.of("attendance", "gate_pass", "incident", "trip", "bus_absence", "bus_message");

    private final Db db;
    private final ObjectMapper json;
    private final Alerts alerts;
    private final Effects effects;
    private final Attached attached;
    private final ApplicationEventPublisher events;

    RecordStore(Db db, ObjectMapper json, Alerts alerts, Effects effects, Attached attached, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.alerts = alerts;
        this.effects = effects;
        this.attached = attached;
        this.events = events;
        readColumns();
    }

    /** The tables themselves say which columns a kind has, so nothing is written down twice. */
    private void readColumns() {
        Set<String> own = Set.of("school_id", "id", "version", "seq", "deleted", "created_by", "updated_at");
        for (var c : db.list("SELECT LOWER(table_name) AS t, LOWER(column_name) AS c, LOWER(data_type) AS d, is_nullable AS n, character_maximum_length AS len "
                + "FROM information_schema.columns WHERE table_schema = SCHEMA() ORDER BY table_name, ordinal_position")) {
            Kind kind = Kinds.BY_NAME.get((String) c.get("t"));
            String name = (String) c.get("c"), type = (String) c.get("d");
            if (kind == null || own.contains(name)) continue;
            long length = c.get("len") instanceof Number n ? n.longValue() : 0;
            Kind.Type t = switch (type) {
                case "date" -> Kind.Type.DATE;
                case "int", "integer" -> Kind.Type.NUMBER;
                case "decimal", "numeric" -> Kind.Type.MONEY;
                case "tinyint", "boolean", "bit" -> Kind.Type.YES_NO;
                default -> length > 60000 ? Kind.Type.STRUCTURE : Kind.Type.TEXT; // MEDIUMTEXT
            };
            kind.columns.put(name, new Kind.Column(name, t, "YES".equals(c.get("n")), (int) Math.min(length, Integer.MAX_VALUE)));
        }
        String missing = Kinds.BY_NAME.values().stream().filter(k -> k.columns.isEmpty()).map(k -> k.name).collect(Collectors.joining(", "));
        if (!missing.isEmpty()) throw new IllegalStateException("No table for: " + missing);
    }

    // ---------------------------------------------------------------- reading

    /** Everything this person may see that changed after since. Removed records come back with deleted = true. */
    @Transactional(readOnly = true)
    public Map<String, Object> read(AuthUser user, long since) {
        Who who = new Who(user, db);
        long now = db.count("SELECT change_seq FROM school WHERE id = ?", user.schoolId());
        Map<String, Object> out = new LinkedHashMap<>();
        Permissions allowed = new Permissions(who, db);
        if (since < now) for (Kind kind : changedSince(who, since)) if (kind.name.equals("student") || allowed.canSee(kind.name)) add(out, kind, who, "seq > " + since + (since == 0 ? " AND deleted = FALSE" : ""));
        return Db.row("seq", now, "now", db.now().toString(), "records", out);
    }

    /** One question to the database for all kinds, so a page that asks for news costs little when there is none. */
    private List<Kind> changedSince(Who who, long since) {
        List<Kind> mine = Kinds.BY_NAME.values().stream().filter(k -> k.readers.stream().anyMatch(r -> who.on(k.name).is(r.who()))).toList();
        if (since == 0) return mine;
        List<Object> params = new ArrayList<>();
        String sql = mine.stream().map(k -> {
            params.addAll(List.of(who.user.schoolId(), since));
            return "SELECT '" + k.name + "' AS name WHERE EXISTS (SELECT 1 FROM " + k.name + " WHERE school_id = ? AND seq > ?)";
        }).collect(Collectors.joining(" UNION ALL "));
        Set<Object> changed = db.raw(sql, params.toArray()).stream().map(r -> r.get("name")).collect(Collectors.toSet());
        return mine.stream().filter(k -> changed.contains(k.name)).toList();
    }

    private void add(Map<String, Object> out, Kind kind, Who person, String condition) {
        Who who = person.on(kind.name);
        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        for (Kind.Reader r : kind.readers) {
            if (!who.is(r.who())) continue;
            List<Object> params = new ArrayList<>(List.of(who.user.schoolId()));
            String filter = r.filter().sql(who, params);
            String columns = r.columns().isEmpty() ? "*" : "id, version, seq, deleted, " + String.join(", ", r.columns());
            String sql = "SELECT " + columns + " FROM " + kind.name + " WHERE school_id = ? AND " + filter + " AND " + condition
                + (kind.latest > 0 ? " ORDER BY seq DESC, id DESC LIMIT " + kind.latest : "");
            for (var row : db.raw(sql, params.toArray())) {
                if (r.mask() != null) r.mask().accept(who, row);
                found.putIfAbsent((String) row.get("id"), send(kind, row));
            }
        }
        if (kind.leaves && !condition.endsWith("deleted = FALSE")) for (var row : db.raw("SELECT id FROM " + kind.name + " WHERE school_id = ? AND " + condition, who.user.schoolId()))
            found.putIfAbsent((String) row.get("id"), Map.of("id", row.get("id"), "deleted", true));
        if (!found.isEmpty()) out.put(kind.name, found.values());
    }

    private Map<String, Object> send(Kind kind, Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        row.forEach((name, value) -> {
            if (Set.of("school_id", "seq", "created_by", "updated_at").contains(name)) return;
            if (name.equals("deleted")) { if (Boolean.TRUE.equals(value)) out.put(name, true); return; }
            Kind.Column c = kind.columns.get(name);
            if (c != null && c.type() == Kind.Type.STRUCTURE && value instanceof String s) value = new RawValue(s);
            if (value != null) out.put(name, value);
        });
        return out;
    }

    // ---------------------------------------------------------------- writing

    /** Applies all changes or none. Returns the changed records as they are now, including those changed by a rule. */
    @Transactional
    public Map<String, Object> write(AuthUser user, List<Change> changes, List<Notice> notices, Log log) {
        if (changes.size() > MAX_CHANGES) throw ApiException.bad("Too many changes at once");
        Who who = new Who(user, db);
        db.update("UPDATE school SET change_seq = change_seq + 1 WHERE id = ?", user.schoolId()); // also makes others wait
        long seq = db.count("SELECT change_seq FROM school WHERE id = ?", user.schoolId());

        Map<Kind, List<Change>> byKind = new TreeMap<>(java.util.Comparator.comparingInt(k -> Kinds.ORDER.indexOf(k.name)));
        for (Change c : changes) {
            Kind kind = Kinds.BY_NAME.get(c.kind());
            if (kind == null || c.id() == null || c.id().isBlank() || c.id().length() > 80) throw ApiException.bad("Unknown record");
            byKind.computeIfAbsent(kind, k -> new ArrayList<>()).add(c);
        }
        Permissions allowed = new Permissions(who, db);
        for (Kind k : byKind.keySet()) if (!allowed.canChange(k.name)) throw ApiException.forbidden("Your school does not let your role change this");
        List<Todo> todo = new ArrayList<>();
        for (var e : byKind.entrySet()) todo.addAll(prepare(who, e.getKey(), e.getValue()));
        for (Todo t : todo) for (Kind.Rule rule : t.kind().rules) rule.check(who.on(t.kind().name), t.before(), t.after());
        for (Todo t : todo) attached.check(who, t.kind().name, t.before(), t.after());
        save(who, seq, todo);
        for (Kind kind : byKind.keySet()) checkStillOwn(who, kind, todo);
        for (Todo t : todo) if (t.after() != null) effects.after(who, seq, t.kind().name, t.before(), t.after());

        Map<Alert, Boolean> told = new LinkedHashMap<>(); // the same notice from two changes is given once
        for (Notice n : notices) told.put(new Alert(user.portal(), n.audience() == null ? List.of("*all") : n.audience(), who.family() || user.portal().equals("employee") ? who.key() : "", "", n.text(), n.page(), n.icon()),
            Set.of("gate", "transport").contains(user.portal()));
        for (Todo t : todo) for (Alert a : alerts.after(who, t.kind().name, t.before(), t.after())) told.merge(a, URGENT.contains(t.kind().name), Boolean::logicalOr);
        tell(user.schoolId(), user.id(), seq, told);
        if (log != null && log.text() != null && !log.text().isBlank()) {
            db.update("INSERT INTO activity (school_id, id, portal, who, text, done_at, seq, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                user.schoolId(), "A" + seq, user.portal(), user.displayName(), cut(log.text(), 500), cut(log.time(), 40), seq, user.id());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Kind kind : Kinds.BY_NAME.values()) {
            if (byKind.containsKey(kind) || Set.of("activity", "notice").contains(kind.name)) add(out, kind, who, "seq = " + seq);
        }
        return Db.row("seq", seq, "now", db.now().toString(), "records", out);
    }

    private List<Todo> prepare(Who person, Kind kind, List<Change> changes) {
        Who who = person.on(kind.name);
        List<Todo> out = new ArrayList<>();
        Map<String, Row> stored = load(who.user, kind, changes.stream().map(Change::id).toList());
        Map<Kind.Writer, List<String>> mustOwn = new HashMap<>();
        for (Change c : changes) {
            Row old = stored.get(c.id());
            boolean live = old != null && !Boolean.TRUE.equals(old.get("deleted"));
            if (c.delete() && !live) continue; // already gone
            if (live ? !Objects.equals(c.version(), old.number("version")) : c.version() != null) throw stale();
            Map<String, Object> set = new LinkedHashMap<>();
            if (!c.delete()) {
                for (var e : (c.set() == null ? Map.<String, Object>of() : c.set()).entrySet()) {
                    Kind.Column column = kind.columns.get(e.getKey());
                    if (column == null) throw ApiException.bad("Unknown field " + e.getKey());
                    set.put(column.name(), value(kind, column, e.getValue()));
                }
                if (live) {
                    Row changed = new Row(c.id(), set);
                    set.keySet().removeIf(name -> !Row.changed(old, changed, name));
                    if (set.isEmpty()) continue;
                } else if (kind.author != null) set.put(kind.author, who.user.displayName());
            }
            Kind.Writer writer = kind.writers.stream()
                .filter(w -> who.is(w.who()) && (c.delete() ? w.remove() || (w.add() && fresh(who, old)) : live ? w.change() : w.add()) && (w.columns().isEmpty() || w.columns().containsAll(set.keySet())))
                .findFirst().orElseThrow(() -> ApiException.forbidden("Your role cannot make this change"));
            if (kind.fill != null && !c.delete()) kind.fill.apply(who, live ? old : null, set);
            if (live) mustOwn.computeIfAbsent(writer, w -> new ArrayList<>()).add(c.id());
            Map<String, Object> next = new LinkedHashMap<>();
            if (live) next.putAll(old.values());
            next.putAll(set);
            out.add(new Todo(kind, new Change(c.kind(), c.id(), old == null ? null : old.number("version"), set, c.delete()), live ? old : null, c.delete() ? null : new Row(c.id(), next)));
        }
        mustOwn.forEach((w, ids) -> { if (countOwn(who, kind, w.filter(), ids) != ids.size()) throw ApiException.forbidden("This record belongs to someone else"); });
        return out;
    }

    /** Undo: people may take back what they have just added themselves. */
    private boolean fresh(Who who, Row r) {
        return r.number("version") == 1 && r.get("created_by") instanceof Number n && n.longValue() == who.user.id()
            && r.get("updated_at") instanceof java.time.LocalDateTime t && t.isAfter(db.now().minusMinutes(10));
    }

    /** A record must also belong to the person after the change, so nobody can write into another class or family. */
    private void checkStillOwn(Who person, Kind kind, List<Todo> todo) {
        Who who = person.on(kind.name);
        List<String> ids = todo.stream().filter(t -> t.kind() == kind && t.after() != null).map(t -> t.change().id()).toList();
        if (ids.isEmpty()) return;
        Filter any = kind.writers.stream().filter(w -> who.is(w.who()) && (w.add() || w.change())).map(Kind.Writer::filter).reduce(Filter::or).orElseThrow();
        if (countOwn(who, kind, any, ids) != ids.size()) throw ApiException.forbidden("This record belongs to someone else");
    }

    private long countOwn(Who who, Kind kind, Filter filter, List<String> ids) {
        if (filter == Filter.ALL) return ids.size();
        List<Object> params = new ArrayList<>(List.of(who.user.schoolId()));
        params.addAll(ids);
        return db.count("SELECT COUNT(*) FROM " + kind.name + " WHERE school_id = ? AND id IN (" + Who.marks(ids.size()) + ") AND " + filter.sql(who, params), params.toArray());
    }

    private Map<String, Row> load(AuthUser user, Kind kind, Collection<String> ids) {
        List<Object> params = new ArrayList<>(List.of(user.schoolId()));
        params.addAll(ids);
        Map<String, Row> out = new HashMap<>();
        for (var r : db.raw("SELECT * FROM " + kind.name + " WHERE school_id = ? AND id IN (" + Who.marks(ids.size()) + ")", params.toArray())) out.put((String) r.get("id"), new Row((String) r.get("id"), r));
        if (new java.util.HashSet<>(ids).size() != ids.size()) throw ApiException.bad("The same record was sent twice");
        return out;
    }

    private void save(Who who, long seq, List<Todo> todo) {
        Map<String, List<Object[]>> batches = new LinkedHashMap<>();
        List<Object[]> history = new ArrayList<>();
        Long school = who.user.schoolId(), user = who.user.id();
        for (Todo t : todo) {
            Change c = t.change();
            List<Object> p = new ArrayList<>();
            String sql;
            if (c.delete()) {
                sql = "UPDATE " + t.kind().name + " SET deleted = TRUE, version = version + 1, seq = ?, updated_at = ? WHERE school_id = ? AND id = ?";
                p.addAll(List.of(seq, db.now(), school, c.id()));
            } else if (c.version() == null) {
                sql = "INSERT INTO " + t.kind().name + " (school_id, id, seq, created_by, updated_at" + c.set().keySet().stream().map(n -> ", " + n).collect(Collectors.joining()) + ") VALUES (" + Who.marks(5 + c.set().size()) + ")";
                p.addAll(java.util.Arrays.asList(school, c.id(), seq, user, db.now()));
                p.addAll(c.set().values());
            } else {
                Map<String, Object> set = new LinkedHashMap<>(c.set());
                if (t.before() == null) t.kind().columns.values().forEach(k -> set.putIfAbsent(k.name(), empty(k))); // comes back after it was removed
                sql = "UPDATE " + t.kind().name + " SET " + set.keySet().stream().map(n -> n + " = ?, ").collect(Collectors.joining()) + "deleted = FALSE, version = version + 1, seq = ?, updated_at = ? WHERE school_id = ? AND id = ?";
                p.addAll(set.values());
                p.addAll(List.of(seq, db.now(), school, c.id()));
            }
            batches.computeIfAbsent(sql, s -> new ArrayList<>()).add(p.toArray());
            Map<String, Object> was = new LinkedHashMap<>();
            if (t.before() != null) (c.delete() ? t.kind().columns.keySet() : c.set().keySet()).forEach(n -> { Object v = t.before().get(n); if (v != null) was.put(n, v.toString()); });
            history.add(new Object[]{school, user, db.now(), t.kind().name, c.id(), c.delete() ? "remove" : t.before() == null ? "add" : "change", json.writeValueAsString(was)});
        }
        batches.forEach(db::updateAll);
        if (!history.isEmpty()) db.updateAll("INSERT INTO record_history (school_id, user_id, done_at, kind, record_id, action, old_values) VALUES (?, ?, ?, ?, ?, ?, ?)", history);
    }

    private final java.util.concurrent.atomic.AtomicInteger noticeNo = new java.util.concurrent.atomic.AtomicInteger();
    /** Notices that no person caused, such as fees that are due soon. once: names under which each is remembered, so it is not repeated. */
    @Transactional
    public void tell(Long school, List<Alert> alerts, List<String> once) {
        db.update("UPDATE school SET change_seq = change_seq + 1 WHERE id = ?", school);
        long seq = db.count("SELECT change_seq FROM school WHERE id = ?", school);
        db.updateAll("INSERT INTO sent_once (school_id, id, sent_on) VALUES (?, ?, ?)", once.stream().map(id -> new Object[]{school, id, db.today()}).toList());
        Map<Alert, Boolean> told = new LinkedHashMap<>();
        alerts.forEach(a -> told.put(a, false));
        tell(school, null, seq, told);
    }

    /** told: notice -> urgent, which means that phones ring in quiet hours too. */
    private void tell(Long school, Long by, long seq, Map<Alert, Boolean> told) {
        if (told.isEmpty()) return;
        String now = db.now().toString().substring(0, 16);
        List<Object[]> rows = new ArrayList<>();
        List<PhoneNews.Item> phones = new ArrayList<>();
        told.forEach((a, urgent) -> {
            rows.add(new Object[]{school, "N" + seq + "-" + (noticeNo.getAndIncrement() & 0xFFFFF), a.portal(), json.writeValueAsString(a.audience()), a.person(), a.classId(), cut(a.text(), 500), cut(a.page(), 40), cut(a.icon(), 20), now, seq, by});
            phones.add(new PhoneNews.Item(a.portal(), a.audience(), a.person(), a.classId(), cut(a.page(), 40), a.locked(), urgent));
        });
        db.updateAll("INSERT INTO notice (school_id, id, portal, audience, person, class_id, text, page, icon, sent_at, seq, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", rows);
        events.publishEvent(new PhoneNews(school, by, phones)); // sent once this is saved
    }

    private static String cut(String s, int n) { return s == null ? "" : s.length() <= n ? s : s.substring(0, n); }
    private static Object empty(Kind.Column c) { return c.nullable() ? null : c.type() == Kind.Type.TEXT ? "" : c.type() == Kind.Type.YES_NO ? false : 0; }
    private static ApiException stale() { return new ApiException(HttpStatus.CONFLICT, "CHANGED", "Someone else has just changed this. The page now shows the latest. Please try again"); }

    private Object value(Kind kind, Kind.Column c, Object v) {
        if (v == null || (v.equals("") && c.type() != Kind.Type.TEXT)) return empty(c);
        try {
            return switch (c.type()) {
                case TEXT -> {
                    String s = v instanceof String x ? x : v.toString();
                    if (s.isEmpty() && c.nullable()) yield null;
                    if (s.length() > c.length()) throw ApiException.bad(Db.label(c.name()) + " is too long. The most is " + c.length() + " letters");
                    yield s;
                }
                case DATE -> LocalDate.parse((String) v);
                case NUMBER -> v instanceof Number n ? new BigDecimal(n.toString()).intValueExact() : Integer.parseInt((String) v);
                case MONEY -> new BigDecimal(v.toString()).setScale(2, java.math.RoundingMode.HALF_UP);
                case YES_NO -> v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
                case STRUCTURE -> json.writeValueAsString(v);
            };
        } catch (DateTimeParseException | ArithmeticException | ClassCastException | NumberFormatException e) {
            throw ApiException.bad(Db.label(c.name()) + " is not valid");
        }
    }
}
