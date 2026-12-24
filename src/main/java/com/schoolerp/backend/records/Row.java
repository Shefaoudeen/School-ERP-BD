package com.schoolerp.backend.records;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;

/** The values of one record, by column. */
record Row(String id, Map<String, Object> values) {
    Object get(String column) { return values.get(column); }
    String text(String column) { return Objects.toString(values.get(column), ""); }
    BigDecimal money(String column) { return values.get(column) instanceof Number n ? new BigDecimal(n.toString()) : BigDecimal.ZERO; }
    int number(String column) { return values.get(column) instanceof Number n ? n.intValue() : 0; }

    /** The column holds a different value than before. */
    static boolean changed(Row before, Row after, String column) {
        if (before == null || after == null) return true;
        Object a = before.get(column), b = after.get(column);
        return a instanceof Number x && b instanceof Number y ? new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString())) != 0 : !Objects.equals(a, b);
    }

    /** The column now holds this value and did not before. */
    static boolean becomes(Row before, Row after, String column, String... values) {
        if (after == null || (before != null && !changed(before, after, column))) return false;
        for (String v : values) if (v.equals(after.text(column))) return true;
        return false;
    }
}
