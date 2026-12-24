package com.schoolerp.backend.records;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.security.AuthUser;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** The signed-in person, with the students and classes that belong to them. Looked up once per request, when needed. */
final class Who {
    final AuthUser user;
    final Db db;
    private final Supplier<List<String>> students, classes;

    Who(AuthUser user, Db db) {
        this.user = user;
        this.db = db;
        this.students = once(this::findStudents);
        this.classes = once(this::findClasses);
    }

    /** True if one of the names is this person's portal ("library") or portal and position ("finance:admin"). */
    boolean is(List<String> names) {
        return names.contains(user.portal()) || names.contains(user.portal() + ":" + user.position()) || names.contains("*")
            || (names.contains("staff") && !family());
    }

    // ---------------------------------------------------------------- approvals handed over by the Principal
    private static final java.util.Map<String, String> DEPUTIES = java.util.Map.of("Vice-Principal", "viceprincipal", "Campus Head", "campushead", "Academic Coordinator", "academics");
    private static final java.util.Map<String, String> HANDED = java.util.Map.of("fee_concession", "conc", "invoice", "conc", "receipt", "conc", "mark_sheet", "marks", "staff_leave", "leave", "purchase_order", "buy");
    private java.util.Set<String> handed;

    /** The same person, or the Principal's stand-in if this kind of decision was handed over to them for these days. */
    Who on(String kind) {
        String what = HANDED.get(kind);
        if (what == null || !user.portal().equals("principal") || user.position().equals("principal") || user.position().equals("management") || !handed().contains(what)) return this;
        return new Who(new AuthUser(user.id(), user.schoolId(), user.schoolName(), user.username(), user.portal(), "principal", user.displayName(), user.title(), user.staffId(), user.studentId(), user.mustChangePassword()), db);
    }

    private java.util.Set<String> handed() {
        if (handed != null) return handed;
        handed = new java.util.HashSet<>();
        for (var r : db.raw("SELECT content FROM setting WHERE school_id = ? AND id = 'delegation' AND deleted = FALSE", user.schoolId())) {
            var d = tools.jackson.databind.json.JsonMapper.shared().readTree((String) r.get("content"));
            String today = db.today().toString();
            if (d.path("on").asBoolean(false) && user.position().equals(DEPUTIES.get(d.path("to").asString(""))) && d.path("f").asString("").compareTo(today) <= 0 && d.path("t").asString("").compareTo(today) >= 0)
                for (var k : d.path("k")) handed.add(k.asString());
        }
        return handed;
    }

    boolean family() { return user.portal().equals("student") || user.portal().equals("parent"); }

    /** A student sees one student: themselves. A parent sees their children. */
    List<String> students() { return students.get(); }

    /** Classes of the children, or the classes a teacher teaches or looks after. */
    List<String> classes() { return classes.get(); }

    /** Names that a private record such as a notification can be addressed to. */
    List<String> keys() {
        List<String> k = new ArrayList<>(List.of(key()));
        if (family()) k.addAll(students());
        return k;
    }

    String key() { return user.key(); }

    private List<String> findStudents() {
        if (user.studentId() != null) return List.of(user.studentId());
        return ids("SELECT student_id AS id FROM account_child WHERE account_id = ?", user.id());
    }

    private List<String> findClasses() {
        if (family()) {
            if (students().isEmpty()) return List.of();
            List<Object> p = new ArrayList<>(List.of(user.schoolId()));
            p.addAll(students());
            return ids("SELECT DISTINCT class_id AS id FROM student WHERE school_id = ? AND class_id IS NOT NULL AND id IN (" + marks(students().size()) + ")", p.toArray());
        }
        if (user.staffId() == null) return List.of();
        return ids("SELECT id FROM school_class WHERE school_id = ? AND teacher_id = ? AND deleted = FALSE "
            + "UNION SELECT class_id AS id FROM allocation WHERE school_id = ? AND staff_id = ? AND deleted = FALSE",
            user.schoolId(), user.staffId(), user.schoolId(), user.staffId());
    }

    private List<String> ids(String sql, Object... params) {
        return db.list(sql, params).stream().map(r -> (String) r.get("id")).toList();
    }

    static String marks(int n) { return String.join(", ", java.util.Collections.nCopies(n, "?")); }

    private static <T> Supplier<T> once(Supplier<T> s) {
        var box = new Object() { T value; };
        return () -> box.value == null ? box.value = s.get() : box.value;
    }
}
