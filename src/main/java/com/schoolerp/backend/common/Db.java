package com.schoolerp.backend.common;

import com.schoolerp.backend.security.AuthUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Small SQL helper. Rows are maps with camelCase keys, ready to be returned as JSON.
 * Table and column names must always come from code, never from a request.
 */
@Component
public class Db {
    private static final RowMapper<Map<String, Object>> ROW = (rs, n) -> {
        var meta = rs.getMetaData();
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            row.put(camel(JdbcUtils.lookupColumnName(meta, i)), plain(JdbcUtils.getResultSetValue(rs, i)));
        }
        return row;
    };

    private static final RowMapper<Map<String, Object>> RAW = (rs, n) -> {
        var meta = rs.getMetaData();
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            Object v = JdbcUtils.getResultSetValue(rs, i);
            row.put(JdbcUtils.lookupColumnName(meta, i).toLowerCase(), plain(v instanceof java.sql.Clob c ? c.getSubString(1, (int) c.length()) : v));
        }
        return row;
    };

    private final JdbcClient jdbc;
    private final Clock clock;
    private final JdbcTemplate batch;

    public Db(JdbcClient jdbc, JdbcTemplate batch, Clock clock) { this.jdbc = jdbc; this.batch = batch; this.clock = clock; }

    public LocalDate today() { return LocalDate.now(clock); }
    public LocalDateTime now() { return LocalDateTime.now(clock); }

    public List<Map<String, Object>> list(String sql, Object... params) {
        return jdbc.sql(sql).params(Arrays.asList(params)).query(ROW).list();
    }

    /** Same as list, with the column names exactly as they are in the database. */
    public List<Map<String, Object>> raw(String sql, Object... params) {
        return jdbc.sql(sql).params(Arrays.asList(params)).query(RAW).list();
    }

    public Optional<Map<String, Object>> one(String sql, Object... params) {
        return list(sql, params).stream().findFirst();
    }

    public long count(String sql, Object... params) {
        return jdbc.sql(sql).params(Arrays.asList(params)).query(Long.class).single();
    }

    public int update(String sql, Object... params) {
        return jdbc.sql(sql).params(Arrays.asList(params)).update();
    }

    /** Runs one statement for many rows in a single trip to the database. */
    public void updateAll(String sql, List<Object[]> rows) { batch.batchUpdate(sql, rows); }

    /** Inserts column/value pairs and returns the new id. */
    public long insert(String table, Map<String, Object> values) {
        String sql = "INSERT INTO " + table + " (" + String.join(", ", values.keySet()) + ") VALUES ("
            + String.join(", ", Collections.nCopies(values.size(), "?")) + ")";
        var key = new GeneratedKeyHolder();
        jdbc.sql(sql).params(new ArrayList<>(values.values())).update(key, "id");
        return key.getKey().longValue();
    }

    /** Notes an action that is not a change of a record, such as a password reset. */
    public void audit(AuthUser user, String action, String kind, Object id, String detail) {
        update("INSERT INTO record_history (school_id, user_id, done_at, kind, record_id, action, old_values) VALUES (?, ?, ?, ?, ?, ?, ?)",
            user.schoolId(), user.id(), now(), kind, String.valueOf(id), action, detail);
    }

    // ---- values

    /** Column/value pairs in order; values may be null. */
    public static Map<String, Object> row(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    public static Long id(Map<String, Object> row, String key) {
        return row.get(key) == null ? null : ((Number) row.get(key)).longValue();
    }

    public static String camel(String column) {
        StringBuilder out = new StringBuilder();
        boolean up = false;
        for (char c : column.toLowerCase().toCharArray()) {
            if (c == '_') { up = true; continue; }
            out.append(up ? Character.toUpperCase(c) : c);
            up = false;
        }
        return out.toString();
    }

    /** "phone_no" becomes "Phone no". */
    public static String label(String name) {
        String s = name.replace('_', ' ');
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static Object plain(Object v) {
        return switch (v) {
            case java.sql.Timestamp t -> t.toLocalDateTime();
            case java.sql.Date d -> d.toLocalDate();
            case java.sql.Time t -> t.toLocalTime();
            case null, default -> v;
        };
    }
}
