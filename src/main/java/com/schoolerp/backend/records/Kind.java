package com.schoolerp.backend.records;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** One kind of record: its table, who may read which rows, who may change what, and its rules. */
final class Kind {
    /** Hides part of a row before it is sent. */
    interface Mask extends BiConsumer<Who, Map<String, Object>> { }

    /** Checks a change. before is null for a new record, after is null for a removed one. Throws ApiException. */
    interface Rule { void check(Who who, Row before, Row after); }

    /** Fills in columns that follow from a change. before is null for a new record; set holds the new values and may be added to. */
    interface Fill { void apply(Who who, Row before, Map<String, Object> set); }

    record Reader(List<String> who, Filter filter, Set<String> columns, Mask mask) { }
    record Writer(List<String> who, boolean add, boolean change, boolean remove, Set<String> columns, Filter filter) { }

    enum Type { TEXT, DATE, NUMBER, MONEY, YES_NO, STRUCTURE }
    record Column(String name, Type type, boolean nullable, int length) { }

    final String name;
    final Map<String, Column> columns = new LinkedHashMap<>(); // filled from the database at start
    final List<Reader> readers = new ArrayList<>();
    final List<Writer> writers = new ArrayList<>();
    final List<Rule> rules = new ArrayList<>();
    Fill fill;
    String author;
    boolean leaves;
    int latest;

    Kind(String name) { this.name = name; }

    private static List<String> list(String names) { return List.of(names.split(" ")); }

    Kind read(String who) { return read(who, Filter.ALL); }
    Kind read(String who, Filter filter) { return read(who, filter, "", null); }
    /** columns: the only ones sent, or empty for all. The first matching line of a person is used, then further lines add rows. */
    Kind read(String who, Filter filter, String columns, Mask mask) {
        readers.add(new Reader(list(who), filter, columns.isEmpty() ? Set.of() : Set.copyOf(list(columns)), mask));
        return this;
    }

    /** may: any of add, change, remove. columns: the only ones that may be written, or empty for all. */
    Kind write(String who, String may, String columns, Filter filter) {
        writers.add(new Writer(list(who), may.contains("add"), may.contains("change"), may.contains("remove"), columns.isEmpty() ? Set.of() : Set.copyOf(list(columns)), filter));
        return this;
    }
    Kind write(String who, String may) { return write(who, may, "", Filter.ALL); }
    Kind write(String who) { return write(who, "add change remove"); }

    Kind rule(Rule rule) { rules.add(rule); return this; }

    Kind fill(Fill f) { fill = f; return this; }

    /** People lose sight of these records when they change, such as a book that came back. The page is told to drop them. */
    Kind leaves() { leaves = true; return this; }

    /** This column always holds the name of the person who adds the record. */
    Kind author(String column) { author = column; return this; }

    /** Only the newest records are sent. */
    Kind latest(int n) { latest = n; return this; }
}
