package com.schoolerp.backend.records;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.error.ApiException;
import com.schoolerp.backend.security.AuthUser;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Which records hold files, and so who may open them: the people who may see the record. */
@Component
public class Attached {
    /** A folder of the file store: how large its files may be, which kinds it takes and who fills it. */
    private record Folder(int megabytes, Set<String> endings, List<String> who) { }
    private static final Set<String> WORK = Set.of("pdf", "doc", "docx", "ppt", "pptx", "xlsx", "sb3", "jpg", "jpeg", "png"), PAPERS = Set.of("pdf", "jpg", "jpeg", "png"), PICTURES = Set.of("jpg", "jpeg", "png");
    private static final List<String> ADMISSIONS = List.of("admissions:admissionhead", "admissions:admissions", "principal:principal", "principal:campushead"); // those who write applications
    private static final Map<String, Folder> FOLDERS = Map.of(
        "homework", new Folder(10, WORK, List.of("teacher", "student", "parent")),
        "material", new Folder(20, WORK, List.of("teacher")),
        "student-docs", new Folder(5, PAPERS, List.of("parent:parent", "administration")),
        "staff-docs", new Folder(5, PAPERS, List.of("employee", "hr:manager", "hr:staff")),
        "bills", new Folder(5, PAPERS, List.of("finance:accountant")),
        "admission-docs", new Folder(5, PAPERS, ADMISSIONS),
        "photos", new Folder(5, PICTURES, List.of("parent:parent", "administration")));

    /** who: narrower than those who see the record. Documents are for the family and the office that checks them. */
    private record Place(String kind, String column, boolean list, List<String> folders, List<String> who) { }
    private static final List<Place> PLACES = List.of(
        new Place("homework", "file_id", false, List.of("homework"), List.of("*")), new Place("submission", "file_id", false, List.of("homework"), List.of("*")),
        new Place("material", "file_id", false, List.of("material"), List.of("*")), new Place("expense", "file_id", false, List.of("bills"), List.of("*")),
        new Place("student", "doc_files", true, List.of("student-docs", "photos"), List.of("parent:parent", "administration")),
        new Place("student", "photo_file", false, List.of("photos"), List.of("*")),
        new Place("application", "doc_files", true, List.of("admission-docs"), ADMISSIONS),
        new Place("staff", "doc_files", true, List.of("staff-docs"), List.of("employee", "hr:manager", "hr:staff")));

    private final Db db;
    private final ObjectMapper json;

    Attached(Db db, ObjectMapper json) { this.db = db; this.json = json; }

    /** Refuses a file that does not belong in this folder. */
    public void checkUpload(AuthUser user, String folder, String ending, long size) {
        Folder f = FOLDERS.get(folder);
        if (f == null) throw ApiException.bad("Unknown folder");
        if (!new Who(user, db).is(f.who())) throw ApiException.forbidden("Your role cannot send this file");
        if (!f.endings().contains(ending)) throw ApiException.bad("This file type is not accepted here");
        if (size > f.megabytes() * 1024L * 1024) throw ApiException.bad("The file is larger than " + f.megabytes() + " MB");
    }

    public boolean mayOpen(AuthUser user, String file) {
        Who who = new Who(user, db);
        Permissions allowed = new Permissions(who, db);
        for (Place p : PLACES) if (who.is(p.who()) && (p.kind().equals("student") || allowed.canSee(p.kind()))) for (Kind.Reader r : Kinds.BY_NAME.get(p.kind()).readers) {
            if (!who.is(r.who()) || !(r.columns().isEmpty() || r.columns().contains(p.column()))) continue;
            List<Object> params = new ArrayList<>(List.of(user.schoolId()));
            String filter = r.filter().sql(who, params);
            params.add(p.list() ? "%\"" + file + "\"%" : file);
            if (db.count("SELECT COUNT(*) FROM " + p.kind() + " WHERE school_id = ? AND " + filter + " AND deleted = FALSE AND " + p.column() + (p.list() ? " LIKE ?" : " = ?"), params.toArray()) > 0) return true;
        }
        return false;
    }

    /** Only the person who sent a file can put it in a record. Otherwise anybody who learns an id could open the file through a record of their own. */
    void check(Who who, String kind, Row before, Row now) {
        for (Place p : PLACES) {
            if (!p.kind().equals(kind) || now == null) continue;
            Set<String> added = files(now, p);
            added.removeAll(files(before, p));
            for (String id : added) {
                String record = kind + "|" + now.id();
                if (db.update("UPDATE stored_file SET kept_in = ? WHERE id = ? AND school_id = ? AND folder IN ('" + String.join("', '", p.folders()) + "') AND ((uploaded_by = ? AND kept_in = '') OR kept_in = ?)", record, id, who.user.schoolId(), who.user.id(), record) == 0)
                    throw ApiException.bad("Please choose the file again");
            }
        }
    }

    private Set<String> files(Row r, Place p) {
        Set<String> out = new HashSet<>();
        String v = r == null ? "" : r.text(p.column());
        if (v.isEmpty()) return out;
        if (!p.list()) out.add(v);
        else for (JsonNode id : json.readTree(v)) out.add(id.asString(""));
        out.remove("");
        return out;
    }

    /** Files older than this that no record uses. */
    public List<Map<String, Object>> unused(LocalDateTime before) {
        StringBuilder sql = new StringBuilder("SELECT f.id, f.place FROM stored_file f WHERE f.created_at < ? AND NOT EXISTS (SELECT 1 FROM school s WHERE s.logo_file = f.id)");
        for (Place p : PLACES) sql.append(" AND NOT EXISTS (SELECT 1 FROM ").append(p.kind()).append(" r WHERE r.school_id = f.school_id AND r.deleted = FALSE AND ")
            .append(p.list() ? "f.kept_in = CONCAT('" + p.kind() + "|', r.id) AND r.doc_files LIKE CONCAT('%', f.id, '%')" : "r." + p.column() + " = f.id").append(")");
        return db.list(sql + " LIMIT 500", before);
    }
}
