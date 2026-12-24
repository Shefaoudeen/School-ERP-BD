package com.schoolerp.backend.records;

import java.util.List;
import java.util.stream.Collectors;

/** Which rows a person may see or change, as an SQL condition. */
interface Filter {
    /** Returns the condition and adds its values to params. */
    String sql(Who who, List<Object> params);

    Filter ALL = (w, p) -> "1 = 1";

    /** The row belongs to the person's own children, or to the student. */
    static Filter child(String column) { return (w, p) -> in(column, w.students(), p); }

    /** The row belongs to a class of the person's children, or to a class the teacher works with. */
    static Filter ownClass(String column) { return (w, p) -> in(column, w.classes(), p); }

    /** The row belongs to this member of staff. */
    static Filter mine(String column) { return (w, p) -> { p.add(w.key()); return column + " = ?"; }; }

    /** The row carries the person's name. */
    static Filter named(String column) { return (w, p) -> { p.add(w.user.displayName()); return column + " = ?"; }; }

    static Filter key(String column) { return (w, p) -> in(column, w.keys(), p); }

    /** The row's list names one of the person's children, or one of their classes. */
    static Filter listsChild(String column) { return (w, p) -> lists(column, w.students(), p); }
    static Filter listsClass(String column) { return (w, p) -> lists(column, w.classes(), p); }

    /** The row points at another record that the person may see. */
    static Filter through(String column, String table, Filter filter) {
        return (w, p) -> {
            p.add(w.user.schoolId());
            return column + " IN (SELECT id FROM " + table + " WHERE school_id = ? AND deleted = FALSE AND " + filter.sql(w, p) + ")";
        };
    }

    static Filter when(String condition) { return (w, p) -> condition; }

    default Filter and(Filter other) { return (w, p) -> "(" + sql(w, p) + " AND " + other.sql(w, p) + ")"; }
    default Filter or(Filter other) { return (w, p) -> "(" + sql(w, p) + " OR " + other.sql(w, p) + ")"; }

    static String in(String column, List<String> values, List<Object> params) {
        if (values.isEmpty()) return "1 = 0";
        params.addAll(values);
        return column + " IN (" + Who.marks(values.size()) + ")";
    }

    private static String lists(String column, List<String> values, List<Object> params) {
        if (values.isEmpty()) return "1 = 0";
        values.forEach(v -> params.add("%\"" + v + "\"%"));
        return values.stream().map(v -> column + " LIKE ?").collect(Collectors.joining(" OR ", "(", ")"));
    }
}
