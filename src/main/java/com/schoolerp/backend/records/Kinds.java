package com.schoolerp.backend.records;

import com.schoolerp.backend.error.ApiException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.schoolerp.backend.records.Filter.ALL;
import static com.schoolerp.backend.records.Filter.child;
import static com.schoolerp.backend.records.Filter.key;
import static com.schoolerp.backend.records.Filter.listsChild;
import static com.schoolerp.backend.records.Filter.listsClass;
import static com.schoolerp.backend.records.Filter.mine;
import static com.schoolerp.backend.records.Filter.named;
import static com.schoolerp.backend.records.Filter.ownClass;
import static com.schoolerp.backend.records.Filter.through;
import static com.schoolerp.backend.records.Filter.when;

/**
 * Who may see and change what. A name is a portal ("library") or a portal and position ("finance:admin");
 * "staff" is everyone except students and parents. What is not written here is not allowed.
 * Order matters: a record is saved after the records it points at.
 */
final class Kinds {
    static final Map<String, Kind> BY_NAME = new LinkedHashMap<>();
    static final List<String> ORDER = new ArrayList<>();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String FAMILY = "student parent";
    private static final String RESULTS = "student parent:parent"; // a guardian does not see marks, fees and messages
    private static final String BOSSES = "principal:management principal:principal principal:campushead";
    private static final String LEADERS = "principal:principal principal:viceprincipal principal:campushead";
    private static final String TEACHERS = "teacher:classteacher teacher:subjectteacher teacher:hod teacher:pe";
    private static final String STAFF_NAMES = "name role_title department subject phone joined_on status";
    private static final String STUDENT_NAMES = "name gender class_id grade roll admission_no parent_name relation phone status";

    private Kinds() { }

    static {
        // ---------------------------------------------------------------- school
        kind("setting").read("*")
            .write("administration principal academics examination admissions finance", "add change")
            .rule((w, a, b) -> need(w, switch (b == null ? "" : b.id()) {
                case "school" -> "administration:administrator administration:it";
                case "permissions" -> "administration:it";
                case "next_year" -> "administration:administrator administration:it";
                case "school_rules" -> "principal:management principal:principal";
                case "delegation" -> "principal:principal principal:management";
                case "weekly_periods", "subject_groups" -> "academics:coordinator academics:academichead";
                case "timetable_state" -> "academics";
                case "fee_rules" -> "finance:admin";
                case "grading", "report_card" -> "examination:controller examination:coordinator";
                default -> "administration:administrator administration:it";
            }))
            .rule((w, a, b) -> {
                if (b != null && b.id().equals("timetable_state") && "Published".equals(at(b, "content", "s")) && !"Published".equals(at(a, "content", "s"))) need(w, "academics:academichead");
                if (b != null && b.id().equals("grading")) need(w, "examination:controller");
            });
        kind("staff")
            .read("hr:manager hr:staff principal administration")
            .read("hr:payroll", ALL, STAFF_NAMES + " licence_until", null)
            .read("employee", mine("id"))
            .read("transport", ALL, STAFF_NAMES + " licence_no licence_until away_on docs", keepDocs("Police check"))
            .read("staff parent student", ALL, STAFF_NAMES, null)
            .write("hr:manager hr:staff", "add change")
            .write("transport:manager", "add change", "name role_title department phone joined_on status licence_no licence_until away_on docs", when("department = 'Transport'"))
            .write("employee", "change", "phone email address emergency_contact docs doc_files", mine("id"))
            // The transport office sees and sets the police check only; the other documents stay as they are
            .fill((w, a, set) -> {
                if (a == null || !w.is(List.of("transport")) || !(set.get("docs") instanceof String s)) return;
                ObjectNode all = read(a, "docs") instanceof ObjectNode o ? o : JSON.createObjectNode();
                all.set("Police check", JSON.readTree(s).path("Police check"));
                set.put("docs", all.toString());
            })
            .rule((w, a, b) -> { if (w.is(List.of("employee"))) { onlyTo(a, b, "docs", "To check"); waitingFiles(a, b, "To check"); } });
        kind("school_class").read("*")
            .write("administration:administrator", "add change remove")
            .write("academics:coordinator academics:academichead", "add change")
            .write("teacher", "change", "remarks_sent", mine("teacher_id"));
        kind("student")
            .read("principal administration admissions examination finance")
            .read(FAMILY, child("id"))
            .read(FAMILY, ownClass("class_id"), "name gender class_id grade roll", null)
            .read("teacher", ownClass("class_id"))
            .read("academics library transport gate hostel", ALL, STUDENT_NAMES, null)
            .write("administration", "add change")
            .write("admissions:admissionhead admissions:admissions principal:principal principal:campushead", "add remove")
            .write("parent:parent", "change", "docs doc_files phone email address uses_app", child("id"))
            // The photo is there when its file is. When the office accepts the photo that a parent sent, it goes on the card
            .fill((w, a, set) -> {
                if (set.containsKey("photo_file")) set.put("photo", !"".equals(set.get("photo_file")));
                else if (Boolean.FALSE.equals(set.get("photo"))) set.put("photo_file", "");
                else if (a != null && !w.family() && "Uploaded".equals(read(a, "docs").path("Photograph").asString(""))) {
                    Map<String, Object> next = new LinkedHashMap<>(a.values());
                    next.putAll(set);
                    Row b = new Row(a.id(), next);
                    String file = read(b, "doc_files").path("Photograph").asString("");
                    if (Boolean.TRUE.equals(b.get("photo")) && List.of("", "Verified").contains(read(b, "docs").path("Photograph").asString(""))
                        && w.db.count("SELECT COUNT(*) FROM stored_file WHERE id = ? AND school_id = ? AND folder = 'photos'", file, w.user.schoolId()) > 0) set.put("photo_file", file);
                }
            })
            .rule((w, a, b) -> { if (w.family()) { onlyTo(a, b, "docs", "Uploaded"); waitingFiles(a, b, "Uploaded"); } })
            .rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Left") && a != null) need(w, "administration:administrator"); })
            .rule((w, a, b) -> {
                // Admissions adds the children of the next session, and may take back only those who have not started
                if (!w.is(List.of("admissions", "principal"))) return;
                Row one = b == null ? a : b;
                if (!"Joining".equals(one.text("status"))) throw ApiException.forbidden("The school office changes students who are at school");
            });
        kind("school_event").read("*")
            .write(LEADERS + " principal:academics administration:administrator academics:coordinator academics:academichead academics:activities");
        kind("circular").leaves()
            .read("principal administration")
            .read("staff", when("status = 'Published'").and(audience("All staff")))
            .read("teacher", when("status = 'Published'").and(listsClass("audience")))
            .read("parent", when("status = 'Published'").and(audience("All parents").or(listsClass("audience"))))
            .read("student", when("status = 'Published'").and(audience("All students").or(listsClass("audience"))))
            .write(LEADERS + " administration:administrator administration:office")
            .rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Published", "Scheduled")) need(w, LEADERS + " administration:administrator"); });
        kind("circular_receipt").read("principal administration").read("*", key("person")).write("*", "add change", "", key("person"));
        kind("sent_message").read("principal").read("administration", named("sent_by")).write("principal administration", "add").author("sent_by").latest(200);
        kind("notice").latest(200).read("*", (w, p) -> {
            p.add(w.user.portal());
            return "portal = ? AND (person = '' OR " + key("person").sql(w, p) + ") AND (class_id = '' OR " + ownClass("class_id").sql(w, p) + ")";
        });
        kind("activity").latest(300)
            .read("staff", (w, p) -> { p.add(w.user.portal()); return "portal = ?" + (List.of("teacher", "employee").contains(w.user.portal()) ? " AND " + named("who").sql(w, p) : ""); })
            .read(FAMILY, named("who"));
        kind("reminder").read("staff", portal()).write("staff", "add change remove", "", portal());
        kind("user_state").read("*", key("person")).write("*", "add change remove", "", mine("person"))
            .fill((w, a, set) -> { if (a == null) set.put("person", w.key()); });

        // ---------------------------------------------------------------- teaching
        kind("allocation").read("staff").read(FAMILY, ownClass("class_id"))
            .write("academics:coordinator academics:hod academics:academichead");
        kind("timetable").read("academics principal").read("staff " + FAMILY, ALL, "published_slots", null)
            .write("academics:timetable academics:academichead academics:coordinator")
            .rule((w, a, b) -> { if (b != null && a != null && Row.changed(a, b, "published_slots")) need(w, "academics:academichead"); });
        kind("chapter_list").read("staff " + FAMILY).write("academics:coordinator academics:academichead");
        kind("chapter_progress").read("staff").write("academics:coordinator academics:hod academics:academichead", "add change")
            .write(TEACHERS, "add change", "", ownClass("class_id"));
        kind("lesson_cover").read("staff").write("academics:coordinator academics:timetable");
        kind("staff_away").read("academics principal").write("academics:coordinator academics:timetable");
        kind("lesson_plan").read("academics principal").read("teacher:hod").read("teacher", mine("staff_id"))
            .write("academics:coordinator academics:hod academics:academichead teacher:hod", "change", "status note log", ALL)
            .write(TEACHERS, "add change remove", "", mine("staff_id"))
            .rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Approved", "Returned")) need(w, "academics:coordinator academics:hod academics:academichead teacher:hod"); });
        kind("follow_up").read("academics principal").write("academics:coordinator academics:hod academics:academichead principal:principal principal:viceprincipal principal:academics", "add change").author("by_name");
        kind("homework").read("teacher", ownClass("class_id")).read(FAMILY, ownClass("class_id")).write("teacher", "add change remove", "", mine("staff_id"));
        kind("submission").read("teacher", through("homework_id", "homework", ownClass("class_id"))).read(FAMILY, child("student_id"))
            .write("teacher", "add change", "", through("homework_id", "homework", mine("staff_id")))
            .write(FAMILY, "add change remove", "homework_id student_id status sent_on late file file_kb file_id note", child("student_id"))
            .rule((w, a, b) -> {
                if (!w.family()) return;
                if (a != null && "Evaluated".equals(a.text("status"))) throw ApiException.bad("This work is already checked");
                if (b != null && !"Submitted".equals(b.text("status"))) throw ApiException.forbidden("Only the teacher can do this");
            });
        kind("classwork").read("teacher", ownClass("class_id")).read(FAMILY, ownClass("class_id")).write("teacher", "add change remove", "", mine("staff_id"));
        kind("material").read("teacher " + FAMILY, listsClass("classes")).write("teacher", "add change remove", "", mine("staff_id"));
        kind("attendance").read("principal administration examination").read("teacher", ownClass("class_id")).read(FAMILY, ownClass("class_id"), "", ownMarks())
            .write("teacher:classteacher teacher:hod", "add change", "", through("class_id", "school_class", mine("teacher_id")))
            .write("principal:principal principal:viceprincipal", "add change remove")
            .rule(notInFuture("day")).author("by_name");
        kind("period_attendance").read("teacher", ownClass("class_id")).write("teacher:subjectteacher teacher:pe teacher:hod teacher:classteacher", "add change", "", ownClass("class_id"))
            .rule(notInFuture("day")).author("by_name");
        kind("student_leave").read("teacher", through("student_id", "student", ownClass("class_id"))).read("principal administration").read(FAMILY, child("student_id"))
            .write("teacher:classteacher teacher:hod", "change", "status note decided_by", through("student_id", "student", through("class_id", "school_class", mine("teacher_id"))))
            .write("parent:parent", "add change remove", "", child("student_id"))
            .rule((w, a, b) -> {
                if (!w.family()) return;
                if (a != null && !"Pending".equals(a.text("status")) && !"Noted".equals(a.text("status"))) throw ApiException.bad("The teacher has already decided on this leave");
                if (b != null && !List.of("Pending", "Noted").contains(b.text("status"))) throw ApiException.forbidden("Only the class teacher can approve leave");
            });
        kind("message_thread").read("teacher", mine("staff_id")).read("parent:parent", child("student_id"))
            .read("finance", when("office = 'Fee office'")).read("administration", when("office <> '' AND office <> 'Fee office'"))
            .write(TEACHERS, "add change", "", mine("staff_id")).write("parent:parent", "add change", "", child("student_id"))
            .write("finance", "change", "messages unread_family unread_staff", when("office = 'Fee office'"))
            .write("administration", "change", "messages unread_family unread_staff", when("office <> '' AND office <> 'Fee office'"))
            .fill((w, a, set) -> {
                if (!set.containsKey("messages")) return;
                set.put("unread_family", !w.family());
                set.put("unread_staff", w.family());
            })
            .rule((w, a, b) -> { if (a != null && b != null && read(b, "messages").size() < read(a, "messages").size() - 1) throw ApiException.bad("Messages cannot be removed"); });
        kind("meeting").read("teacher", mine("staff_id")).read("parent:parent", child("student_id"))
            .read("parent:parent", through("staff_id", "staff", when("1 = 1")), "staff_id day at_time status", null)
            .write("parent:parent", "add change remove", "", child("student_id"))
            .rule((w, a, b) -> {
                if (b == null || (a != null && !Row.changed(a, b, "at_time"))) return;
                if (w.db.count("SELECT COUNT(*) FROM meeting WHERE school_id = ? AND staff_id = ? AND day = ? AND at_time = ? AND deleted = FALSE AND id <> ?",
                    w.user.schoolId(), b.text("staff_id"), b.get("day"), b.text("at_time"), b.id()) > 0) throw ApiException.conflict("This time has just been taken. Please choose another");
            });

        // ---------------------------------------------------------------- exams
        kind("exam").read("staff").read(FAMILY)
            .write("examination:controller", "add change remove");
        kind("exam_paper").leaves().read("examination principal academics teacher").read(FAMILY, through("exam_id", "exam", when("timetable_published = TRUE")))
            .write("examination:controller examination:coordinator");
        kind("mark_sheet").leaves().read("examination principal academics").read("teacher", ownClass("class_id"))
            .read(RESULTS, ownClass("class_id").and(publishedResult()), "", ownMarks().andThen((w, r) -> r.remove("log"))::accept)
            .write("examination:controller examination:coordinator", "add change")
            .write("principal:principal principal:viceprincipal principal:academics", "change", "status note log", ALL)
            .write(TEACHERS, "add change", "exam_id class_id subject status marks note log", taughtHere())
            .rule((w, a, b) -> {
                if (b == null) return;
                if (Row.becomes(a, b, "status", "Approved")) need(w, "examination:controller principal:principal principal:viceprincipal principal:academics");
                if (w.user.portal().equals("teacher")) {
                    if (a != null && !List.of("Not started", "In progress", "Returned", "").contains(a.text("status"))) throw ApiException.bad("These marks were already sent to the exam office");
                    if (!List.of("Not started", "In progress", "Submitted").contains(b.text("status"))) throw ApiException.forbidden("Only the exam office can do this");
                } else if (a != null && "Approved".equals(a.text("status")) && Row.changed(a, b, "marks") && !Row.changed(a, b, "status")) throw ApiException.bad("Reopen the marks before changing them");
            });
        kind("exam_result").leaves().read("examination principal academics").read("teacher", ownClass("class_id")).read(RESULTS, ownClass("class_id").and(when("published IS NOT NULL")))
            .write("examination:controller examination:coordinator")
            .rule((w, a, b) -> { if (b != null && b.get("published") != null && Row.changed(a, b, "published")) need(w, "examination:controller"); });
        kind("report_remark").read("examination").read(RESULTS, child("student_id")).read("teacher", through("student_id", "student", ownClass("class_id")))
            .write("teacher:classteacher teacher:hod", "add change", "", through("student_id", "student", through("class_id", "school_class", mine("teacher_id"))));

        // ---------------------------------------------------------------- admissions, front desk and gate
        kind("enquiry").read("admissions principal").write("admissions principal:principal principal:campushead", "add change");
        kind("application").read("admissions principal").read("administration", when("status = 'Enrolled'")).write("admissions:admissionhead admissions:admissions principal:principal principal:campushead", "add change")
            .rule((w, a, b) -> { if (a != null && Row.becomes(a, b, "status", "Offered", "Declined", "Waitlisted")) need(w, "admissions:admissionhead principal:principal principal:campushead"); });
        kind("admission_seat").read("admissions principal").write("admissions:admissionhead", "add change");
        kind("appointment").read("admissions gate principal").write("admissions:admissionhead admissions:admissions admissions:frontoffice admissions:reception");
        kind("phone_note").read("admissions").write("admissions:frontoffice admissions:reception");
        kind("visitor").read("gate admissions principal").write("gate admissions:frontoffice admissions:reception admissions:admissionhead").author("by_name");
        kind("gate_pass").read("gate admissions principal").read("teacher", through("student_id", "student", ownClass("class_id"))).read("parent", child("student_id"))
            .write("gate admissions:frontoffice admissions:reception", "add change remove").author("by_name")
            .rule((w, a, b) -> {
                if (Row.becomes(a, b, "status", "Approved", "Declined") && "Student".equals(b.text("type"))) need(w, "gate:supervisor admissions:frontoffice");
                if (Row.becomes(a, b, "status", "Left") && (a == null || !"Approved".equals(a.text("status")))) throw ApiException.bad("This early departure is not approved");
            });
        kind("gate_entry").read("gate").write("gate", "add remove").author("by_name").latest(1000);
        kind("pickup").read("gate").write("gate", "add remove").author("by_name");
        kind("pickup_person").read("gate administration").read("parent", listsChild("student_ids")).write("parent:parent", "add change remove", "", listsChild("student_ids"))
            .write("administration", "change", "status", ALL)
            .rule((w, a, b) -> {
                if (w.family() && Row.becomes(a, b, "status", "Active") && !(a != null && "Suspended".equals(a.text("status")))) throw ApiException.forbidden("The school office approves people who collect a child");
                if (w.family() && Row.becomes(a, b, "status", "Suspended") && !(a != null && "Active".equals(a.text("status")))) throw ApiException.bad("The school office has not approved this person yet");
                if (w.family() && b != null) for (JsonNode id : read(b, "student_ids")) if (!w.students().contains(id.asString())) throw ApiException.forbidden("This is not your child");
            });
        kind("incident").read("gate principal").write("gate", "add change").author("by_name").rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Closed")) need(w, "gate:supervisor"); });
        kind("banned_person").read("gate admissions").write("gate:supervisor");

        // ---------------------------------------------------------------- fees and accounts
        for (String k : List.of("fee_head", "fee_category", "fee_rate", "fee_term")) kind(k).read("finance principal parent:parent").write("finance:admin", "add change");
        kind("fee_plan").read("finance").write("finance:accountant finance:admin", "add change");
        kind("invoice").read("finance " + BOSSES).read("parent:parent", child("student_id")).write("finance:accountant finance:clerk finance:admin", "add change remove")
            .rule((w, a, b) -> {
                if (b == null) { if (a.money("paid").signum() > 0) throw ApiException.bad("This bill already has a payment"); return; }
                if (a != null && Row.changed(a, b, "student_id")) throw ApiException.bad("A bill cannot be moved to another student");
                if (a == null || Row.changed(a, b, "items")) need(w, "finance:accountant finance:admin");
            });
        kind("receipt").read("finance " + BOSSES).read("parent:parent", child("student_id")).write("finance:accountant finance:clerk", "add change remove").write("finance:admin", "change").author("by_name")
            .rule(ledger("amount student_id bill_lines day mode reference"))
            .rule((w, a, b) -> {
                if (b == null) return;
                BigDecimal sum = BigDecimal.ZERO;
                for (JsonNode line : read(b, "bill_lines")) sum = sum.add(line.get(1).asDecimal());
                if (sum.compareTo(b.money("amount")) != 0) throw ApiException.bad("The receipt lines do not add up to the amount");
                if (a != null && Row.becomes(a, b, "status", "Cancelled")) need(w, "finance:admin");
                if (a != null && "Cancelled".equals(a.text("status")) && Row.changed(a, b, "status")) throw ApiException.bad("A cancelled receipt cannot be used again");
            });
        kind("fee_payment").read("finance").read("parent:parent", child("student_id")).write("parent:parent", "add remove", "", child("student_id")).write("finance:accountant", "change", "status receipt_id", ALL)
            .rule((w, a, b) -> { if (w.family() && !"Waiting".equals((b == null ? a : b).text("status"))) throw ApiException.bad("The fee office has already checked this payment"); });
        kind("bank_line").read("finance").write("finance:accountant", "add change").write("finance:admin", "change", "matched_to", ALL).rule(ledger("day details reference amount"));
        kind("expense").read("finance").write("finance:accountant", "add change remove").write("finance:admin", "change", "status note", ALL).author("by_name").rule(ledger("amount"))
            .rule((w, a, b) -> {
                if (Row.becomes(a, b, "status", "Approved") && (a != null || b.money("amount").compareTo(limit(w, "expense")) > 0)) need(w, "finance:admin");
                if (Row.becomes(a, b, "status", "Paid") && (a == null || !"Approved".equals(a.text("status")))) throw ApiException.bad("This expense is not approved yet");
            });
        kind("expense_budget").read("finance").write("finance:admin", "add change");
        kind("month_total").read("finance " + BOSSES);
        kind("fee_concession").read("finance " + BOSSES).write("finance:accountant finance:admin", "add change remove").write(BOSSES, "add change")
            .rule((w, a, b) -> {
                if (!Row.becomes(a, b, "status", "Approved", "Declined")) return;
                boolean approve = "Approved".equals(b.text("status"));
                if (w.user.portal().equals("finance")) {
                    need(w, "finance:admin");
                    if (approve && b.money("amount").compareTo(limit(w, "concession")) > 0) throw ApiException.bad("Only the Principal can approve a concession this large");
                } else if (approve && b.money("amount").compareTo(rule(w, "lim")) > 0) need(w, "principal:management");
            });
        kind("refund").read("finance").write("finance:accountant finance:admin", "add change remove").author("by_name").rule(ledger("amount student_id receipt_id"))
            .rule((w, a, b) -> {
                if (Row.becomes(a, b, "status", "Approved")) need(w, "finance:admin");
                if (Row.becomes(a, b, "status", "Paid") && (a == null || !"Approved".equals(a.text("status")))) throw ApiException.bad("This refund is not approved yet");
            });
        kind("cash_close").read("finance").write("finance:accountant", "add remove").author("by_name");

        // ---------------------------------------------------------------- staff and pay
        kind("staff_attendance").read("hr principal").read("employee", ALL, "", (w, r) -> { keep(r, "marks", List.of(w.key())); keep(r, "times", List.of(w.key())); r.remove("marked"); })
            .write("hr:manager hr:staff", "add change")
            .rule((w, a, b) -> { if (b != null && b.id().compareTo(w.db.today().toString()) > 0) throw ApiException.bad("This day is still to come"); });
        kind("staff_leave").read("hr principal academics").read("teacher employee", mine("staff_id"))
            .read("transport", when("status = 'Approved'").and(through("staff_id", "staff", when("department = 'Transport'"))), "staff_id from_on to_on status", null)
            .write("hr:manager hr:staff", "add change remove").write(LEADERS, "change", "status cover_id unpaid_days note log", ALL)
            .write("teacher employee", "add remove", "", mine("staff_id"))
            .rule((w, a, b) -> {
                if (w.is(List.of("teacher", "employee"))) {
                    boolean ahead = b == null && "Approved".equals(a.text("status")) && a.get("from_on") instanceof java.time.LocalDate d && d.isAfter(w.db.today());
                    if (!ahead && !"Waiting".equals((b == null ? a : b).text("status"))) throw ApiException.bad("This leave is already decided");
                    return;
                }
                if (Row.becomes(a, b, "status", "Approved", "Declined")) {
                    need(w, "hr:manager " + LEADERS);
                    if (w.user.staffId() != null && w.user.staffId().equals(b.text("staff_id"))) throw ApiException.forbidden("Someone else has to decide on your own leave");
                }
            });
        kind("leave_opening").read("hr principal").read("employee", mine("id")).write("hr:manager", "add change");
        kind("attendance_correction").read("hr").read("employee", mine("staff_id")).write("hr:manager hr:staff", "change", "status note", ALL).write("employee", "add remove", "", mine("staff_id")).rule(waitingOnly());
        kind("staff_request").read("hr").read("employee", mine("staff_id")).write("hr:manager hr:staff", "change", "status note", ALL).write("employee", "add remove", "", mine("staff_id")).rule(waitingOnly());
        kind("staff_exit").read("hr").write("hr:manager").write("hr:staff", "change", "clearances", ALL);
        kind("salary").read("hr:manager hr:payroll").write("hr:manager", "add change");
        kind("salary_change").read("hr:manager hr:payroll").write("hr:manager", "add remove");
        kind("pay_adjustment").read("hr:manager hr:payroll").write("hr:payroll hr:manager", "add change remove");
        kind("payroll").leaves().read("hr:manager hr:payroll").read("employee", when("status = 'Paid'"), "", (w, r) -> {
                ArrayNode own = JSON.createArrayNode();
                if (r.get("rows_json") instanceof String s) for (JsonNode n : JSON.readTree(s)) if (n.get("id").asString().equals(w.key())) own.add(n);
                r.put("rows_json", own.toString());
            })
            .write("hr:manager hr:payroll", "add change")
            .rule((w, a, b) -> {
                if (a != null && "Paid".equals(a.text("status"))) throw ApiException.bad("This payroll is already paid");
                if (Row.becomes(a, b, "status", "Approved")) need(w, "hr:manager");
                if (Row.becomes(a, b, "status", "Paid") && (a == null || !"Approved".equals(a.text("status")))) throw ApiException.bad("This payroll is not approved yet");
            });

        // ---------------------------------------------------------------- library
        kind("book").read("library").read(FAMILY, when("removed = FALSE"), "title author category copies lost shelf reference_only", null).write("library:librarian", "add change remove").write("library:assistant", "change", "lost", ALL);
        kind("book_loan").leaves().read("library").read("principal", when("returned_on IS NULL"), "due_on", null).read(FAMILY, key("member_id")).read(FAMILY, when("returned_on IS NULL"), "book_id", null)
            .write("library", "add change remove")
            .write(FAMILY, "change", "due_on renewals", key("member_id"))
            .rule((w, a, b) -> {
                if (w.family() && (a.number("renewals") > 0 || b.number("renewals") != 1)) throw ApiException.bad("A book can be renewed once");
                if (w.family() && a.get("due_on") instanceof java.time.LocalDate old && b.get("due_on") instanceof java.time.LocalDate next && (old.isBefore(w.db.today()) || next.isAfter(old.plusDays(loanDays(w))))) throw ApiException.bad("This book cannot be renewed any more");
                if (a == null && w.db.count("SELECT copies - lost - (SELECT COUNT(*) FROM book_loan l WHERE l.school_id = b.school_id AND l.book_id = b.id AND l.returned_on IS NULL AND l.deleted = FALSE) "
                    + "FROM book b WHERE b.school_id = ? AND b.id = ?", w.user.schoolId(), b.text("book_id")) < 1) throw ApiException.conflict("No copy of this book is left");
            });
        kind("book_reservation").leaves().read("library").read(FAMILY, key("member_id")).read(FAMILY, when("status IN ('Ready', 'Waiting')"), "book_id day status", null)
            .write("library", "add change remove").write(FAMILY, "add remove", "", key("member_id"));
        kind("library_fine").read("library").read(FAMILY, key("member_id")).write("library", "add change remove")
            .rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Cancelled")) need(w, "library:librarian"); });

        // ---------------------------------------------------------------- transport
        kind("vehicle").read("transport principal").read(FAMILY, ALL, "name reg_no status", null).write("transport:manager").write("transport:staff transport:driver transport:attendant", "change", "status km", ALL);
        kind("bus_route").read("transport principal gate administration " + FAMILY).write("transport:manager");
        kind("bus_seat").read("transport gate principal administration finance").read("teacher", through("student_id", "student", ownClass("class_id"))).read(FAMILY, child("student_id"))
            .write("transport:manager transport:staff administration");
        kind("trip").read("transport principal").read(FAMILY, (w, p) -> { p.add(w.db.today()); return "day = ?"; }, "day route_id leg status minutes_late at_stop vehicle_id driver_id reason", null)
            .write("transport", "add change").rule(notInFuture("day"));
        kind("bus_absence").read("transport").read("parent", child("student_id")).write("parent", "add remove", "", child("student_id"));
        kind("vehicle_repair").read("transport principal").write("transport", "add change").author("by_name")
            .rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Booked") && a != null && "Waiting for approval".equals(a.text("status"))) need(w, "transport:manager"); });
        kind("seat_request").read("transport").read(FAMILY, child("student_id")).write("transport:manager transport:staff", "change", "status note", ALL).write(FAMILY, "add remove", "", child("student_id")).rule(waitingOnly());
        kind("bus_message").read("transport").write("transport:manager transport:staff", "add");

        // ---------------------------------------------------------------- store and repairs
        kind("stock_item").read("facilities principal").write("facilities:store facilities:manager facilities:lab", "add change").write("facilities:maintenance", "change", "quantity", ALL).write("facilities:procurement", "change", "price", ALL);
        kind("stock_move").read("facilities").write("facilities", "add change remove").author("by_name");
        kind("asset").read("facilities").write("facilities:manager", "add change");
        kind("vendor").read("facilities principal").write("facilities:manager facilities:procurement", "add change");
        kind("purchase_order").read("facilities principal").write("facilities", "add change").write(BOSSES, "change", "status note approved_by level log", ALL).author("by_name")
            .rule((w, a, b) -> {
                if (!Row.becomes(a, b, "status", "Approved", "Declined")) return;
                need(w, "facilities:manager " + BOSSES);
                if (!w.is(List.of("principal")) || "Declined".equals(b.text("status"))) return;
                BigDecimal price = b.money("price");
                if (price.signum() == 0) price = w.db.raw("SELECT price FROM stock_item WHERE school_id = ? AND id = ?", w.user.schoolId(), b.text("item_id")).stream().findFirst().map(r -> r.get("price") instanceof BigDecimal p ? p : BigDecimal.ZERO).orElse(BigDecimal.ZERO);
                if (price.multiply(BigDecimal.valueOf(b.number("quantity"))).compareTo(rule(w, "buy")) > 0) need(w, "principal:management");
            });
        kind("repair_job").read("facilities principal").write("facilities " + LEADERS, "add change").author("by_name")
            .rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Closed")) need(w, "facilities:manager " + LEADERS); });

        // ---------------------------------------------------------------- office and hostel
        kind("transfer_certificate").read("administration").write("administration:administrator administration:office", "add change")
            .rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Issued", "Declined")) need(w, "administration:administrator"); });
        kind("record_request").read("administration").read(FAMILY, child("student_id")).write("administration:administrator administration:office", "add change").write(FAMILY, "add remove", "", child("student_id"))
            .rule((w, a, b) -> { if (Row.becomes(a, b, "status", "Approved", "Declined")) need(w, "administration:administrator"); }).rule(waitingOnly()).author("by_name");
        kind("hostel_room").read("hostel").write("hostel:warden", "add change");
        kind("hostel_stay").read("hostel").read(FAMILY, child("student_id")).write("hostel:warden", "add change")
            .rule((w, a, b) -> {
                if (b == null || !"Staying".equals(b.text("status")) || (a != null && "Staying".equals(a.text("status")) && !Row.changed(a, b, "room_id") && !Row.changed(a, b, "student_id"))) return;
                Long school = w.user.schoolId();
                if (w.db.count("SELECT COUNT(*) FROM hostel_stay WHERE school_id = ? AND student_id = ? AND status = 'Staying' AND deleted = FALSE AND id <> ?", school, b.text("student_id"), b.id()) > 0) throw ApiException.bad("This student has a room already");
                if (w.db.count("SELECT COUNT(*) FROM hostel_stay WHERE school_id = ? AND room_id = ? AND status = 'Staying' AND deleted = FALSE AND id <> ?", school, b.text("room_id"), b.id())
                    >= w.db.count("SELECT COALESCE(MAX(beds), 0) FROM hostel_room WHERE school_id = ? AND id = ? AND status = 'Open' AND deleted = FALSE", school, b.text("room_id"))) throw ApiException.bad("This room has no free bed");
            });
        kind("hostel_leave").read("hostel").read(FAMILY, child("student_id")).write("hostel", "add change").write("parent", "add remove", "", child("student_id"));
        BY_NAME.get("hostel_leave").rule((w, a, b) -> {
            if (Row.becomes(a, b, "status", "Approved", "Declined")) need(w, "hostel:warden");
            if (w.family() && !"Waiting".equals((b == null ? a : b).text("status"))) throw ApiException.bad("This leave is already decided");
        });
        kind("hostel_check").read("hostel").write("hostel", "add change").author("by_name");
    }

    private static Kind kind(String name) {
        Kind k = new Kind(name);
        BY_NAME.put(name, k);
        ORDER.add(name);
        return k;
    }

    // ---------------------------------------------------------------- rules

    private static void need(Who w, String who) {
        if (!w.is(List.of(who.split(" ")))) throw ApiException.forbidden("Your role cannot make this decision");
    }

    /** Families and staff can only add or take back a request that nobody has decided yet. */
    private static Kind.Rule waitingOnly() {
        return (w, a, b) -> {
            if (!w.family() && !w.user.portal().equals("employee")) return;
            if (!"Waiting".equals((b == null ? a : b).text("status"))) throw ApiException.bad("This request is already decided");
        };
    }

    /** What is written in an account book stays: these fields cannot change, and only the person who added a record can take it back, within ten minutes. */
    private static Kind.Rule ledger(String columns) {
        return (w, a, b) -> {
            if (a != null && b == null) {
                boolean fresh = a.get("updated_at") instanceof java.time.LocalDateTime t && t.isAfter(w.db.now().minusMinutes(10));
                if (!fresh || !(a.get("created_by") instanceof Number n) || n.longValue() != w.user.id()) throw ApiException.bad("This entry can no longer be removed");
            } else if (a != null) for (String c : columns.split(" ")) if (Row.changed(a, b, c)) throw ApiException.bad("This entry cannot be changed any more");
        };
    }

    private static Kind.Rule notInFuture(String column) {
        return (w, a, b) -> { if (b != null && b.get(column) instanceof java.time.LocalDate d && d.isAfter(w.db.today())) throw ApiException.bad("This day is still to come"); };
    }

    /** Every changed entry of a list such as documents may only be set to this value. */
    private static void onlyTo(Row a, Row b, String column, String value) {
        if (a == null || b == null || !Row.changed(a, b, column)) return;
        JsonNode was = read(a, column), now = read(b, column);
        for (var e : now.properties()) if (!e.getValue().equals(was.get(e.getKey())) && !value.equals(e.getValue().asString())) throw ApiException.forbidden("The school office checks documents");
        for (var e : was.properties()) if (!now.has(e.getKey())) throw ApiException.forbidden("The school office checks documents");
    }

    /** A new file always has to be checked: nobody can swap the file of a document the office has accepted. */
    private static void waitingFiles(Row a, Row b, String waiting) {
        if (a == null || b == null || !Row.changed(a, b, "doc_files")) return;
        JsonNode was = read(a, "doc_files"), now = read(b, "doc_files"), docs = read(b, "docs");
        for (var e : now.properties()) if (!e.getValue().equals(was.get(e.getKey())) && !waiting.equals(docs.path(e.getKey()).asString(""))) throw ApiException.forbidden("The school office checks documents");
        for (var e : was.properties()) if (!now.has(e.getKey())) throw ApiException.forbidden("The school office checks documents");
    }

    private static long loanDays(Who w) {
        return w.db.raw("SELECT content FROM setting WHERE school_id = ? AND id = 'library_rules'", w.user.schoolId()).stream().findFirst()
            .map(r -> JSON.readTree((String) r.get("content")).path("student").path("days").asLong(14)).orElse(14L);
    }
    private static BigDecimal limit(Who w, String name) { return setting(w, "fee_rules", name); }
    private static BigDecimal rule(Who w, String name) { return setting(w, "school_rules", name); }
    private static BigDecimal setting(Who w, String id, String name) {
        return w.db.raw("SELECT content FROM setting WHERE school_id = ? AND id = ?", w.user.schoolId(), id).stream().findFirst()
            .map(r -> JSON.readTree((String) r.get("content")).path(name)).filter(JsonNode::isNumber).map(JsonNode::asDecimal).orElse(BigDecimal.ZERO);
    }

    // ---------------------------------------------------------------- what is hidden

    private static Filter portal() { return (w, p) -> { p.add(w.user.portal()); return "portal = ?"; }; }
    private static Filter audience(String group) { return (w, p) -> { p.add("%\"" + group + "\"%"); return "(audience LIKE '%\"Everyone\"%' OR audience LIKE ?)"; }; }

    private static Filter publishedResult() {
        return (w, p) -> { p.add(w.user.schoolId()); return "CONCAT(exam_id, '|', class_id) IN (SELECT id FROM exam_result WHERE school_id = ? AND deleted = FALSE AND published IS NOT NULL)"; };
    }

    /** A teacher enters marks for the subjects they teach in a class. */
    private static Filter taughtHere() {
        return (w, p) -> { p.add(w.user.schoolId()); p.add(w.key()); return "CONCAT(class_id, '|', subject) IN (SELECT id FROM allocation WHERE school_id = ? AND deleted = FALSE AND staff_id = ?)"; };
    }

    private static Kind.Mask ownMarks() { return (w, r) -> { keep(r, "marks", w.students()); r.remove("by_name"); }; }
    private static Kind.Mask keepDocs(String name) { return (w, r) -> keep(r, "docs", List.of(name)); }

    private static void keep(Map<String, Object> row, String column, List<String> names) {
        if (!(row.get(column) instanceof String s) || !(JSON.readTree(s) instanceof ObjectNode all)) return;
        ObjectNode out = JSON.createObjectNode();
        for (String n : names) if (all.has(n)) out.set(n, all.get(n));
        row.put(column, out.toString());
    }

    private static JsonNode read(Row r, String column) { return r != null && r.get(column) instanceof String s ? JSON.readTree(s) : JSON.nullNode(); }
    private static String at(Row r, String column, String name) { return read(r, column).path(name).asString(""); }
}
