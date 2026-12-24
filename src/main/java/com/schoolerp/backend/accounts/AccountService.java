package com.schoolerp.backend.accounts;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.error.ApiException;
import com.schoolerp.backend.security.AuthService;
import com.schoolerp.backend.security.AuthUser;
import com.schoolerp.backend.security.Portals;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Schools and logins. A new login gets a one-time password that must be changed at first sign-in. */
@Service
public class AccountService implements ApplicationRunner {
    record NewAccount(String username, String portal, String position, String name, String title, String staffId, String studentId, List<String> children) { }

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    private final Db db;
    private final PasswordEncoder encoder;
    private final String bootstrapPassword;

    AccountService(Db db, PasswordEncoder encoder, @Value("${schoolerp.bootstrap-password:}") String bootstrapPassword) {
        this.db = db;
        this.encoder = encoder;
        this.bootstrapPassword = bootstrapPassword;
    }

    /** First start: creates the "platform" login, which adds schools. */
    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (db.count("SELECT COUNT(*) FROM user_account") > 0) return;
        boolean generated = bootstrapPassword.isBlank();
        String password = generated ? AuthService.randomText(12) : bootstrapPassword;
        insert(null, "platform", password, new NewAccount("platform", Portals.PLATFORM, "owner", "Platform owner", "", null, null, List.of()));
        // Shown once and useless after the first sign-in, when it must be changed.
        log.info("\n\n  FIRST SIGN-IN\n  Username: platform\n  Password: {}\n", generated ? password : "the one in BOOTSTRAP_PASSWORD");
    }

    // ---------------------------------------------------------------- schools

    List<Map<String, Object>> schools() {
        return db.list("SELECT s.id, s.code, s.name, s.active, s.created_at, s.logo_file AS logo, "
            + "(SELECT COUNT(*) FROM student t WHERE t.school_id = s.id AND t.deleted = FALSE AND t.status = 'Active') AS students, "
            + "(SELECT COUNT(*) FROM user_account u WHERE u.school_id = s.id) AS logins FROM school s ORDER BY s.name");
    }

    /** A new school starts with the standard settings and one login for its IT administrator, who creates the others. */
    @Transactional
    Map<String, Object> createSchool(AuthUser user, String code, String name, String username, String adminName) {
        long id = db.insert("school", Db.row("code", code.trim().toUpperCase(), "name", name.trim(), "created_at", db.now()));
        db.update("INSERT INTO setting (school_id, id, content, seq) SELECT ?, id, content, 1 FROM default_setting", id);
        db.update("UPDATE school SET change_seq = 1 WHERE id = ?", id);
        db.one("SELECT content FROM setting WHERE school_id = ? AND id = 'school'", id).ifPresent(r ->
            db.update("UPDATE setting SET content = ? WHERE school_id = ? AND id = 'school'", withYear(String.valueOf(r.get("content")), db.today()), id));
        String password = AuthService.randomText(9);
        insert(id, username, password, new NewAccount(username, "administration", "it", adminName, "IT administrator", null, null, List.of()));
        db.audit(user, "add", "school", id, name);
        return Map.of("id", id, "username", username.trim().toLowerCase(), "temporaryPassword", password);
    }

    /** The school year that is running: 1 June to 31 May. The School Administrator can change it. */
    private static String withYear(String content, LocalDate today) {
        int y = today.getMonthValue() < 6 ? today.getYear() - 1 : today.getYear();
        var school = (ObjectNode) JsonMapper.shared().readTree(content);
        school.putObject("year").put("session", session(y)).put("from", y + "-06-01").put("to", (y + 1) + "-05-31").put("term", "Term 1").put("next", session(y + 1));
        return school.toString();
    }
    private static String session(int y) { return y + "-" + String.valueOf(y + 1).substring(2); }

    @Transactional
    void setSchoolActive(AuthUser user, long id, boolean active) {
        if (db.update("UPDATE school SET active = ? WHERE id = ?", active, id) == 0) throw ApiException.notFound("School");
        db.audit(user, active ? "open" : "close", "school", id, null);
    }

    List<Map<String, Object>> admins(long school) {
        return db.list("SELECT id, username, display_name, last_seen_at FROM user_account WHERE school_id = ? AND portal = 'administration' AND position = 'it' AND active = TRUE ORDER BY display_name, id", school);
    }

    @Transactional
    Map<String, Object> resetAdmin(AuthUser user, long school, long id) {
        var a = db.one("SELECT * FROM user_account WHERE id = ? AND school_id = ? AND portal = 'administration' AND position = 'it' FOR UPDATE", id, school).orElseThrow(() -> ApiException.notFound("Login"));
        return newPassword(user, id, a);
    }

    /** The name on every screen. */
    @Transactional
    void renameSchool(AuthUser user, String name) { db.update("UPDATE school SET name = ? WHERE id = ?", name.trim(), user.schoolId()); }

    // ---------------------------------------------------------------- logins

    List<Map<String, Object>> accounts(AuthUser user) {
        return db.list("SELECT id, username, portal, position, display_name, title, staff_id, student_id, active, must_change_password, last_seen_at "
            + "FROM user_account WHERE school_id = ? ORDER BY display_name, id", user.schoolId());
    }

    @Transactional
    Map<String, Object> create(AuthUser user, NewAccount n) {
        Portals.check(n.portal(), n.position());
        List<String> children = n.children() == null ? List.of() : n.children();
        boolean student = n.portal().equals("student"), parent = n.portal().equals("parent"), staff = List.of("teacher", "employee").contains(n.portal());
        if (student != (n.studentId() != null)) throw ApiException.bad("Choose the student this login is for");
        if (parent == children.isEmpty()) throw ApiException.bad("Choose the children of this parent");
        if (staff && n.staffId() == null) throw ApiException.bad("Choose the member of staff this login is for");
        String name = n.name();
        if (student) name = person(user, "student", n.studentId());
        if (n.staffId() != null) name = person(user, "staff", n.staffId());
        for (String c : children) person(user, "student", c);
        if (name == null || name.isBlank()) throw ApiException.bad("Enter a name");
        String username = n.username() == null || n.username().isBlank() ? free(name) : n.username().trim().toLowerCase();
        String password = AuthService.randomText(9);
        long id = insert(user.schoolId(), username, password, new NewAccount(username, n.portal(), n.position(), name, n.title(), n.staffId(), n.studentId(), children));
        db.audit(user, "add", "login", id, username + " " + n.portal());
        return Map.of("id", id, "username", username, "temporaryPassword", password);
    }

    /** Logins for every student of a class and their parents who have none. Brothers and sisters share one parent login. */
    @Transactional
    List<Map<String, Object>> createForClass(AuthUser user, String classId) {
        List<Map<String, Object>> made = new ArrayList<>();
        String prefix = db.one("SELECT code FROM school WHERE id = ? FOR UPDATE", user.schoolId()).orElseThrow().get("code").toString().toLowerCase();
        for (var s : db.list("SELECT id, name, admission_no, parent_name, phone FROM student WHERE school_id = ? AND class_id = ? AND deleted = FALSE AND status = 'Active' ORDER BY roll", user.schoolId(), classId)) {
            String id = (String) s.get("id"), no = ((String) s.get("admissionNo")).toLowerCase();
            if (db.count("SELECT COUNT(*) FROM user_account WHERE school_id = ? AND student_id = ?", user.schoolId(), id) == 0) {
                made.add(account(user, new NewAccount(prefix + "." + no, "student", "student", (String) s.get("name"), "", null, id, List.of()), s));
            }
            if (db.count("SELECT COUNT(*) FROM account_child c JOIN user_account a ON a.id = c.account_id WHERE a.school_id = ? AND c.student_id = ?", user.schoolId(), id) == 0) {
                var family = db.list("SELECT id FROM student WHERE school_id = ? AND parent_name = ? AND phone = ? AND deleted = FALSE", user.schoolId(), s.get("parentName"), s.get("phone")).stream().map(r -> (String) r.get("id")).toList();
                made.add(account(user, new NewAccount(prefix + ".p-" + no, "parent", "parent", (String) s.get("parentName"), "", null, null, family), s));
            }
        }
        db.audit(user, "add", "logins of a class", classId, made.size() + " logins");
        return made;
    }

    private Map<String, Object> account(AuthUser user, NewAccount n, Map<String, Object> student) {
        String password = AuthService.randomText(9);
        insert(user.schoolId(), n.username(), password, n);
        return Db.row("name", n.name(), "portal", n.portal(), "student", student.get("name"), "phone", student.get("phone"), "username", n.username(), "temporaryPassword", password);
    }

    @Transactional
    void setActive(AuthUser user, long id, boolean active) {
        other(user, id);
        db.update("UPDATE user_account SET active = ? WHERE id = ?", active, id);
        if (!active) db.update("DELETE FROM auth_token WHERE user_id = ?", id);
        db.audit(user, active ? "allow" : "suspend", "login", id, null);
    }

    @Transactional
    void setRole(AuthUser user, long id, String portal, String position) {
        var a = other(user, id);
        Portals.check(portal, position);
        Set<String> people = new LinkedHashSet<>(List.of("student", "parent", "teacher", "employee"));
        if (!portal.equals(a.get("portal")) && (people.contains(portal) || Set.of("student", "parent").contains(a.get("portal")))) {
            throw ApiException.bad("This login belongs to a person in another portal. Add a new login instead");
        }
        db.update("UPDATE user_account SET portal = ?, position = ? WHERE id = ?", portal, position, id);
        db.update("DELETE FROM auth_token WHERE user_id = ?", id);
        db.audit(user, "change role", "login", id, portal + " " + position);
    }

    /** Also unlocks the login and signs it out everywhere. */
    @Transactional
    Map<String, Object> resetPassword(AuthUser user, long id) {
        return newPassword(user, id, other(user, id));
    }

    private Map<String, Object> newPassword(AuthUser user, long id, Map<String, Object> a) {
        String password = AuthService.randomText(9);
        db.update("UPDATE user_account SET password_hash = ?, must_change_password = TRUE, failed_logins = 0, locked_until = NULL WHERE id = ?", encoder.encode(password), id);
        db.update("DELETE FROM auth_token WHERE user_id = ?", id);
        db.audit(user, "reset password", "login", id, null);
        return Map.of("username", a.get("username"), "temporaryPassword", password);
    }

    private Map<String, Object> other(AuthUser user, long id) {
        if (user.id().equals(id)) throw ApiException.bad("You cannot change your own login here");
        return db.one("SELECT * FROM user_account WHERE id = ? AND school_id = ? FOR UPDATE", id, user.schoolId()).orElseThrow(() -> ApiException.notFound("Login"));
    }

    private String person(AuthUser user, String table, String id) {
        return (String) db.one("SELECT name FROM " + table + " WHERE school_id = ? AND id = ? AND deleted = FALSE AND status <> 'Left'", user.schoolId(), id)
            .orElseThrow(() -> ApiException.bad("This person is no longer at the school")).get("name");
    }

    /** Short and easy to remember: the first name, kavitha, or kavitha2 if it is taken. Initials and titles are skipped. */
    private String free(String name) {
        String base = Arrays.stream(name.toLowerCase().replaceFirst("^(dr|mr|mrs|ms)\\.? ", "").split("[^a-z0-9]+")).filter(w -> w.length() >= 3).findFirst().orElse("user");
        for (int i = 1; ; i++) {
            String u = i == 1 ? base : base + i;
            if (u.length() >= 3 && db.count("SELECT COUNT(*) FROM user_account WHERE username = ?", u) == 0) return u;
        }
    }

    private long insert(Long schoolId, String username, String password, NewAccount n) {
        long id = db.insert("user_account", Db.row("school_id", schoolId, "username", username.trim().toLowerCase(), "password_hash", encoder.encode(password),
            "portal", n.portal(), "position", n.position(), "display_name", n.name(), "title", n.title() == null ? "" : n.title(), "staff_id", n.staffId(), "student_id", n.studentId(), "created_at", db.now()));
        if (n.children() == null || n.children().isEmpty()) return id;
        // The office sees which families can use the app
        db.update("UPDATE school SET change_seq = change_seq + 1 WHERE id = ?", schoolId);
        for (String c : n.children()) {
            db.update("INSERT INTO account_child (account_id, student_id) VALUES (?, ?)", id, c);
            db.update("UPDATE student SET uses_app = TRUE, version = version + 1, seq = (SELECT change_seq FROM school WHERE id = ?) WHERE school_id = ? AND id = ?", schoolId, schoolId, c);
        }
        return id;
    }
}
