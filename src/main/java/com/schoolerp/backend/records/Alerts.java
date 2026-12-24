package com.schoolerp.backend.records;

import com.schoolerp.backend.common.Db;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Tells people in other portals when something that concerns them has happened. */
@Component
class Alerts {
    /** person: one member of staff or student. classId: everyone of one class. Both empty: everyone in the portal with one of these positions. */
    record Alert(String portal, List<String> audience, String person, String classId, String text, String page, String icon, String locked) {
        /** locked: what a locked phone shows, without names. Empty: a sentence chosen by the page. */
        Alert(String portal, List<String> audience, String person, String classId, String text, String page, String icon) { this(portal, audience, person, classId, text, page, icon, ""); }
    }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    private static final List<String> EVERYONE = List.of("*all");
    /** Staff whose portals have no page for announcements and events: they read them in the notice itself, on the page with all alerts. */
    private static final List<String> STAFF = List.of("teacher", "gate", "transport", "finance", "hr", "library", "facilities", "hostel", "admissions", "academics", "examination");
    private static final int NOT_A_DELAY = 180; // minutes. A trip started this late was entered afterwards

    private final ObjectMapper json;

    Alerts(ObjectMapper json) { this.json = json; }

    List<Alert> after(Who w, String kind, Row before, Row now) {
        List<Alert> out = new ArrayList<>();
        if (now == null) {
            if (kind.equals("staff_leave") && before.text("status").equals("Approved") && !w.user.portal().equals("hr"))
                out.add(to("hr", List.of("HR Manager", "HR Staff"), name(w, "staff", before.text("staff_id")) + " no longer takes the leave from " + day(before, "from_on"), "leave", "cal"));
            if (kind.equals("school_event") && coming(w, before)) event(out, "Cancelled: " + before.text("title") + " on " + day(before, "day"));
            return out;
        }
        boolean added = before == null;
        String status = now.text("status"), portal = w.user.portal();
        boolean decided = Row.becomes(before, now, "status", "Approved", "Declined");
        switch (kind) {
            case "staff_leave" -> {
                if (added && status.equals("Waiting")) {
                    String text = name(w, "staff", now.text("staff_id")) + " asked for leave from " + day(now, "from_on");
                    if (!portal.equals("hr")) out.add(to("hr", List.of("HR Manager", "HR Staff"), text, "leave", "cal"));
                    out.add(to("principal", List.of("Principal", "Vice-Principal", "Campus Head"), text, "approvals", "cal"));
                }
                if (decided) for (String p : List.of("employee", "teacher")) out.add(person(p, now.text("staff_id"), "Your leave from " + day(now, "from_on") + " is " + status.toLowerCase(), "leave", "cal"));
            }
            case "student_leave" -> {
                String student = now.text("student_id");
                if (added) {
                    String teacher = one(w, "SELECT c.teacher_id AS v FROM student s JOIN school_class c ON c.school_id = s.school_id AND c.id = s.class_id WHERE s.school_id = ? AND s.id = ?", student);
                    if (!teacher.isEmpty()) out.add(person("teacher", teacher, name(w, "student", student) + (status.equals("Noted") ? ": the parent explained the absence of " : ": leave asked from ") + day(now, "from_on"), "leave", "cal"));
                } else if (decided) family(out, w, student, "The leave from " + day(now, "from_on") + " is " + status.toLowerCase(), "attendance", "cal");
            }
            case "homework" -> { if (added) for (String p : List.of("student", "parent")) out.add(new Alert(p, EVERYONE, "", now.text("class_id"), "New work in " + now.text("subject") + ": " + now.text("title"), now.text("kind").equals("as") && p.equals("student") ? "assignments" : "homework", "book")); }
            case "submission" -> {
                if (!w.family() && Row.becomes(before, now, "status", "Evaluated", "Returned")) {
                    String title = one(w, "SELECT title AS v FROM homework WHERE school_id = ? AND id = ?", now.text("homework_id"));
                    family(out, w, now.text("student_id"), title + (status.equals("Returned") ? " was sent back. Please redo it" : " is checked"), "homework", status.equals("Returned") ? "alert" : "check");
                }
            }
            case "circular" -> {
                if (Row.becomes(before, now, "status", "Published")) circular(out, now, "New announcement: ");
                else if (!added && status.equals("Published") && now.number("reminders") > before.number("reminders")) circular(out, now, "Please read: ");
            }
            case "school_event" -> {
                if (coming(w, now) && (added || Row.changed(before, now, "day") || Row.changed(before, now, "title")))
                    event(out, (now.text("type").equals("Holiday") ? "Holiday: " : added ? "New in the calendar: " : "Changed in the calendar: ") + now.text("title") + " on " + day(now, "day"));
            }
            case "exam" -> {
                if (yes(now, "timetable_published") && !(before != null && yes(before, "timetable_published")))
                    for (var g : w.db.raw("SELECT DISTINCT grade FROM exam_paper WHERE school_id = ? AND exam_id = ? AND deleted = FALSE", w.user.schoolId(), now.id()))
                        examTimetable(out, w, ((Number) g.get("grade")).intValue(), now.text("name") + " timetable is ready", "An exam timetable is ready");
            }
            case "exam_paper" -> {
                boolean moved = added || Row.changed(before, now, "day") || Row.changed(before, now, "session");
                if (moved && (coming(w, now) || (!added && coming(w, before))) && w.db.count("SELECT COUNT(*) FROM exam WHERE school_id = ? AND id = ? AND timetable_published = TRUE", w.user.schoolId(), now.text("exam_id")) > 0)
                    examTimetable(out, w, now.number("grade"), name(w, "exam", now.text("exam_id")) + " timetable has changed. Please look at it again", "An exam timetable has changed");
            }
            case "incident" -> {
                if (added && now.text("type").equals("Unknown person at pickup")) // the name of this type is in the gate portal's live.js
                    out.add(new Alert("principal", List.of("Principal", "Vice-Principal", "Campus Head"), "", "", "An unknown person asked for " + name(w, "student", now.text("student_id")) + " at the gate. " + now.text("details"), "alerts", "alert", "Urgent: please read a message from the gate"));
            }
            case "trip" -> { if (w.db.today().equals(now.get("day"))) trip(out, w, before, now); }
            case "attendance" -> {
                if (w.db.today().equals(now.get("day"))) {
                    JsonNode was = read(before), marks = read(now);
                    for (var e : marks.properties()) if ("A".equals(e.getValue().asString()) && !"A".equals(was.path(e.getKey()).asString("")))
                        out.add(person("parent", e.getKey(), first(name(w, "student", e.getKey())) + " is marked absent today", "attendance", "alert"));
                }
            }
            case "message_thread" -> {
                if (added || Row.changed(before, now, "messages")) {
                    if (portal.equals("parent")) {
                        if (now.get("staff_id") != null) out.add(person("teacher", now.text("staff_id"), w.user.displayName() + " wrote: " + now.text("subject"), "parents", "msg"));
                        else if (now.text("office").equals("Fee office")) out.add(to("finance", List.of("Accountant", "Fee Clerk"), w.user.displayName() + " wrote: " + now.text("subject"), "dues", "msg"));
                        else out.add(to("administration", List.of("Office Staff", "School Administrator"), w.user.displayName() + " wrote: " + now.text("subject"), "requests", "msg"));
                    } else out.add(person("parent", now.text("student_id"), w.user.displayName() + " sent you a message: " + now.text("subject"), "messages", "msg"));
                }
            }
            case "meeting" -> { if (added && portal.equals("parent")) out.add(person("teacher", now.text("staff_id"), w.user.displayName() + " booked a meeting on " + day(now, "day") + ", " + now.text("at_time"), "parents", "cal")); }
            case "gate_pass" -> {
                if (!now.text("type").equals("Student")) break;
                String child = name(w, "student", now.text("student_id"));
                if (added && status.equals("Waiting")) {
                    if (portal.equals("gate")) out.add(to("admissions", List.of("Front Office Staff"), "Early departure for " + child + " is waiting", "desk", "out"));
                    else out.add(to("gate", List.of("Security Supervisor"), "Early departure for " + child + " is waiting", "passes", "door"));
                }
                if (decided) out.add(portal.equals("gate") ? to("admissions", List.of("Front Office Staff", "Receptionist"), "Early departure for " + child + " is " + status.toLowerCase(), "desk", "out")
                    : to("gate", EVERYONE, "Early departure for " + child + " is " + status.toLowerCase(), "passes", "door"));
                if (Row.becomes(before, now, "status", "Left")) out.add(person("parent", now.text("student_id"), first(child) + " left school early with " + now.text("collector"), "attendance", "out"));
            }
            case "seat_request" -> {
                if (added) out.add(to("transport", List.of("Transport Manager", "Transport Staff"), "Seat request for " + name(w, "student", now.text("student_id")), "students", "users"));
                if (!added && decided) family(out, w, now.text("student_id"), "Your bus stop request is " + status.toLowerCase(), "transport", "bus");
            }
            case "bus_absence" -> { if (added) out.add(to("transport", EVERYONE, name(w, "student", now.text("student_id")) + " is not taking the bus home on " + day(now, "day"), "students", "bus")); }
            case "reminder" -> {
                String[] key = now.id().split("\\|"); // teacher|homework|student
                if (portal.equals("finance") && key.length == 2 && (added || Row.changed(before, now, "state")) && !now.text("state").isEmpty())
                    out.add(person("parent", key[1], "Fees are due for " + first(name(w, "student", key[1])) + ". Please open the Fees page", "fees", "rupee"));
                if (added && portal.equals("administration") && key.length == 2 && key[1].startsWith("d"))
                    out.add(person("parent", key[1].substring(1), "Please send the missing documents of " + first(name(w, "student", key[1].substring(1))), "documents", "file"));
                if (added && portal.equals("academics") && key.length == 2) {
                    String teacher = one(w, "SELECT staff_id AS v FROM lesson_plan WHERE school_id = ? AND id = ?", key[1]);
                    if (!teacher.isEmpty()) out.add(person("teacher", teacher, "Please send your lesson plan: " + one(w, "SELECT title AS v FROM lesson_plan WHERE school_id = ? AND id = ?", key[1]), "lessons", "file"));
                }
                if (portal.equals("library") && key.length == 2 && (added || Row.changed(before, now, "state")) && !now.text("state").isEmpty()) {
                    String member = one(w, "SELECT member_id AS v FROM book_loan WHERE school_id = ? AND id = ?", key[1]),
                        text = "Please bring back “" + one(w, "SELECT b.title AS v FROM book_loan l JOIN book b ON b.school_id = l.school_id AND b.id = l.book_id WHERE l.school_id = ? AND l.id = ?", key[1]) + "”. It is overdue";
                    family(out, w, member, text, "library", "book");
                    for (String p : List.of("employee", "teacher")) out.add(person(p, member, text, "dashboard", "book"));
                }
                String[] paper = key.length == 2 ? key[1].split("~") : new String[0]; // doc~staff~name of the document
                if (added && portal.equals("hr") && paper.length == 3) for (String p : List.of("employee", "teacher"))
                    out.add(person(p, paper[1], "HR needs your " + paper[2].toLowerCase() + ". Please send it", p.equals("employee") ? "profile" : "dashboard", "file"));
                String[] sheet = key.length == 2 ? key[1].split("~") : new String[0]; // exam~class~subject
                if (added && portal.equals("examination") && sheet.length == 3) {
                    String teacher = one(w, "SELECT staff_id AS v FROM allocation WHERE school_id = ? AND id = ?", sheet[1] + "|" + sheet[2]);
                    if (!teacher.isEmpty()) out.add(person("teacher", teacher, "Please finish the " + name(w, "exam", sheet[0]) + " marks of " + sheet[1] + " " + sheet[2], "marks", "alert"));
                }
                if (added && portal.equals("teacher") && key.length == 3) family(out, w, key[2], "Please send your work: " + one(w, "SELECT title AS v FROM homework WHERE school_id = ? AND id = ?", key[1]), "homework", "book");
            }
            case "bus_message" -> {
                String route = now.text("route");
                List<Object> p = new ArrayList<>(List.of(w.user.schoolId()));
                if (!route.equals("all")) p.add(route);
                for (var s : w.db.raw("SELECT id FROM bus_seat WHERE school_id = ? AND deleted = FALSE" + (route.equals("all") ? "" : " AND route_id = ?"), p.toArray())) family(out, w, (String) s.get("id"), now.text("body"), "transport", "bus");
            }
            case "record_request" -> {
                if (added && w.family()) out.add(to("administration", List.of("Office Staff", "School Administrator"), now.text("type") + " asked for " + name(w, "student", now.text("student_id")), "requests", "msg"));
                if (!added && decided) family(out, w, now.text("student_id"), now.text("type") + (status.equals("Approved") ? " is ready" : " was declined"), "documents", status.equals("Approved") ? "check" : "x");
            }
            case "pickup_person" -> {
                if (w.family() && Row.becomes(before, now, "status", "Waiting")) out.add(to("administration", List.of("Office Staff", "School Administrator"), "A parent added " + now.text("name") + " to collect a child", "requests", "users"));
                if (!w.family() && Row.becomes(before, now, "status", "Active", "Declined")) for (JsonNode s : json.readTree(now.text("student_ids")))
                    out.add(person("parent", s.asString(), now.text("name") + (status.equals("Active") ? " can now collect your child" : " was not accepted. Please contact the office"), "children", "users"));
            }
            case "invoice" -> { if (added) out.add(person("parent", now.text("student_id"), now.text("title") + " is due on " + day(now, "due_on"), "fees", "rupee")); }
            case "receipt" -> { if (added) out.add(person("parent", now.text("student_id"), "Payment of ₹" + now.money("amount").toBigInteger() + " received. Receipt " + now.id(), "fees", "check")); }
            case "fee_payment" -> {
                if (Row.becomes(before, now, "status", "Not found")) out.add(person("parent", now.text("student_id"), "The fee office could not find your payment " + now.text("reference"), "fees", "alert"));
                if (added) out.add(to("finance", List.of("Accountant"), w.user.displayName() + " reported a payment of ₹" + now.money("amount").toBigInteger(), "bank", "bank")); }
            case "fee_concession" -> {
                String child = name(w, "student", now.text("student_id"));
                if (Row.becomes(before, now, "status", "With the Principal")) out.add(to("principal", List.of("Principal", "Campus Head"), "Concession for " + child + " is waiting", "approvals", "rupee"));
                if (decided && portal.equals("principal")) out.add(to("finance", List.of("Finance Administrator", "Accountant"), "The concession for " + child + " is " + status.toLowerCase(), "relief", "pct"));
            }
            case "purchase_order" -> {
                if (added && portal.equals("facilities")) out.add(to("principal", List.of("Principal", "Campus Head"), "Purchase request for " + name(w, "stock_item", now.text("item_id")), "approvals", "cart"));
                if (decided && portal.equals("principal")) out.add(to("facilities", List.of("Facilities Manager", "Procurement Officer", "Store Keeper"), "The purchase of " + name(w, "stock_item", now.text("item_id")) + " is " + status.toLowerCase(), "records", "cart"));
            }
            case "repair_job" -> {
                if (added && portal.equals("principal")) out.add(to("facilities", List.of("Facilities Manager"), now.text("details") + ", " + now.text("place"), "repairs", "wrench"));
                if (status.equals("Assigned") && (Row.changed(before, now, "assigned_to") || Row.becomes(before, now, "status", "Assigned"))) {
                    String worker = one(w, "SELECT id AS v FROM staff WHERE school_id = ? AND name = ? AND deleted = FALSE", now.text("assigned_to"));
                    if (!worker.isEmpty()) out.add(person("facilities", worker, (now.text("returned_note").isEmpty() ? "New repair in " : "Not done yet in ") + now.text("place") + ": " + now.text("details"), "repairs", "wrench"));
                }
            }
            case "mark_sheet" -> {
                String what = now.text("class_id") + " " + now.text("subject");
                if (Row.becomes(before, now, "status", "Submitted") && portal.equals("teacher")) out.add(to("examination", List.of("Exam Coordinator"), what + " marks are ready to verify", "marks", "clip"));
                if (Row.becomes(before, now, "status", "Verified") && portal.equals("examination")) out.add(to("principal", List.of("Principal", "Vice-Principal", "Academic Coordinator"), what + " marks are waiting for approval", "approvals", "award"));
                if (Row.becomes(before, now, "status", "Returned")) {
                    String teacher = one(w, "SELECT staff_id AS v FROM allocation WHERE school_id = ? AND id = ?", now.text("class_id") + "|" + now.text("subject"));
                    if (!teacher.isEmpty()) out.add(person("teacher", teacher, what + " marks were returned: " + now.text("note"), "marks", "alert"));
                }
            }
            case "hostel_leave" -> {
                if (w.family() && added) out.add(to("hostel", List.of("Hostel Warden"), name(w, "student", now.text("student_id")) + " asks for leave from " + day(now, "from_on"), "leave", "out"));
                if (decided && !w.family()) out.add(person("parent", now.text("student_id"), "Hostel leave for " + first(name(w, "student", now.text("student_id"))) + " from " + day(now, "from_on") + " is " + status.toLowerCase(), "dashboard", "out"));
            }
            case "sent_message" -> {
                String text = w.user.displayName() + ": " + now.text("body");
                if (added && !now.text("people").isEmpty()) for (JsonNode id : json.readTree(now.text("people"))) {
                    boolean child = !one(w, "SELECT id AS v FROM student WHERE school_id = ? AND id = ?", id.asString()).isEmpty();
                    for (String p : child ? List.of("parent") : List.of("teacher", "employee")) out.add(person(p, id.asString(), text, "dashboard", "send"));
                }
            }
            case "exam_result" -> {
                if (now.get("published") != null && (added || before.get("published") == null)) {
                    String exam = name(w, "exam", now.text("exam_id"));
                    for (String p : List.of("student", "parent")) out.add(new Alert(p, EVERYONE, "", now.text("class_id"), exam + " results are published", "exams", "award"));
                }
            }
            case "lesson_plan" -> { if (Row.becomes(before, now, "status", "Approved", "Returned")) out.add(person("teacher", now.text("staff_id"), "Lesson plan “" + now.text("title") + "” was " + status.toLowerCase(), "lessons", "file")); }
            case "follow_up" -> {
                String teacher = one(w, "SELECT staff_id AS v FROM allocation WHERE school_id = ? AND id = ?", now.text("class_id") + "|" + now.text("subject"));
                if (added && !teacher.isEmpty()) out.add(person("teacher", teacher, now.text("class_id") + " " + now.text("subject") + ": " + now.text("details") + " Due " + day(now, "due_on"), "lessons", "book"));
            }
            case "lesson_cover" -> { if (now.get("staff_id") != null) out.add(person("teacher", now.text("staff_id"), "Please cover " + now.text("class_id") + ", period " + (now.number("period") + 1) + " on " + day(now, "day"), "timetable", "clock")); }
            case "attendance_correction" -> {
                if (added) out.add(to("hr", List.of("HR Staff", "HR Manager"), name(w, "staff", now.text("staff_id")) + " asked to correct " + day(now, "day") + " to " + now.text("wanted").toLowerCase(), "attendance", "clip"));
                else if (decided) out.add(person("employee", now.text("staff_id"), "Your correction for " + day(now, "day") + " is " + status.toLowerCase(), "attendance", "check"));
            }
            case "staff_request" -> {
                if (added) out.add(to("hr", List.of("HR Staff", "HR Manager"), name(w, "staff", now.text("staff_id")) + " asked to change: " + now.text("topic").toLowerCase(), "staff", "user"));
                else if (decided) out.add(person("employee", now.text("staff_id"), "Your request to change " + now.text("topic").toLowerCase() + " is " + status.toLowerCase(), "profile", "check"));
            }
            case "payroll" -> { if (Row.becomes(before, now, "status", "Paid")) out.add(to("employee", EVERYONE, "A new payslip is ready", "payslips", "wallet")); }
            case "book_reservation" -> { if (Row.becomes(before, now, "status", "Ready") && !w.family()) out.add(person("student", now.text("member_id"), name(w, "book", now.text("book_id")) + " is kept for you until " + day(now, "hold_until"), "library", "lib")); }
            case "library_fine" -> { if (added && status.equals("Due")) out.add(person("student", now.text("member_id"), "Library fine of ₹" + now.money("amount").toBigInteger() + ": " + now.text("reason"), "library", "alert")); }
            default -> { }
        }
        return out;
    }

    private void circular(List<Alert> out, Row c, String start) {
        String text = start + c.text("title"), list = c.text("audience");
        boolean all = list.contains("\"Everyone\"");
        if (all || list.contains("\"All parents\"")) out.add(to("parent", EVERYONE, text, "announcements", "horn"));
        if (all || list.contains("\"All students\"")) out.add(to("student", EVERYONE, text, "announcements", "horn"));
        if (all || list.contains("\"All staff\"")) {
            out.add(to("employee", EVERYONE, text, "notices", "horn"));
            for (String p : STAFF) out.add(new Alert(p, EVERYONE, "", "", text + ". " + c.text("body"), "alerts", "horn", "There is a new announcement"));
        }
        if (!all) for (JsonNode a : json.readTree(list)) if (!a.asString().startsWith("All ")) for (String p : List.of("parent", "student")) out.add(new Alert(p, EVERYONE, "", a.asString(), text, "announcements", "horn"));
    }

    private static void event(List<Alert> out, String text) {
        for (String p : List.of("parent", "student")) out.add(to(p, EVERYONE, text, "calendar", "cal"));
        out.add(new Alert("employee", EVERYONE, "", "", text, "alerts", "cal", "The school calendar has changed"));
        for (String p : STAFF) out.add(new Alert(p, EVERYONE, "", "", text, "alerts", "cal", "The school calendar has changed"));
    }

    private static void examTimetable(List<Alert> out, Who w, int grade, String text, String locked) {
        for (var c : w.db.raw("SELECT DISTINCT class_id FROM student WHERE school_id = ? AND grade = ? AND deleted = FALSE AND class_id IS NOT NULL", w.user.schoolId(), grade))
            for (String p : List.of("student", "parent")) out.add(new Alert(p, EVERYONE, "", (String) c.get("class_id"), text, "exams", "cal", locked));
    }

    // ---------------------------------------------------------------- the school bus

    private record Rider(String id, String name, int stop) { }

    /** Parents hear only what the crew has entered: a child nobody has marked is never reported as being on the bus. */
    private void trip(List<Alert> out, Who w, Row before, Row now) {
        boolean morning = now.text("leg").equals("am"), running = now.text("status").equals("On the way");
        int at = now.number("at_stop"), was = before == null ? -1 : before.number("at_stop");
        Set<String> on = ids(now, "boarded"), off = ids(now, "absent"), newOn = new HashSet<>(on), newOff = new HashSet<>(off);
        newOn.removeAll(ids(before, "boarded"));
        newOff.removeAll(ids(before, "absent"));
        boolean moved = at != was, arrived = Row.becomes(before, now, "status", "Finished");
        if (!moved && !arrived && newOn.isEmpty() && newOff.isEmpty()) return;

        // Where the bus stops, in the order of this trip, and when it should be there. The same as legStops in the transport portal.
        List<String> stops = new ArrayList<>(), times = new ArrayList<>();
        String route = one(w, "SELECT stops AS v FROM bus_route WHERE school_id = ? AND id = ?", now.text("route_id"));
        for (JsonNode s : json.readTree(route == null || route.isEmpty() ? "[]" : route)) { stops.add(s.path("id").asString("")); times.add(s.path(morning ? "am" : "pm").asString("")); }
        JsonNode bell = setting(w, "bus_times");
        if (morning) { stops.add("sch"); times.add(bell.path("school").asString("")); }
        else { Collections.reverse(stops); Collections.reverse(times); stops.addFirst("sch"); times.addFirst(bell.path("leaves").asString("")); }
        List<Rider> riders = w.db.raw("SELECT s.id, s.name, b.stop_id FROM bus_seat b JOIN student s ON s.school_id = b.school_id AND s.id = b.student_id WHERE b.school_id = ? AND b.route_id = ? AND b.deleted = FALSE", w.user.schoolId(), now.text("route_id"))
            .stream().map(r -> new Rider((String) r.get("id"), first((String) r.get("name")), stops.indexOf((String) r.get("stop_id")))).toList();

        Set<String> excused = newOff.isEmpty() ? Set.of() : excused(w, morning);
        for (Rider r : riders) {
            boolean reached = !morning || r.stop() <= at; // nobody gets on at a stop where the bus has not been
            if (newOn.contains(r.id()) && reached) bus(out, r, r.name() + (morning ? " is on the school bus" : " is on the bus home"), morning ? "Your child is on the school bus" : "Your child is on the bus home");
            else if (newOff.contains(r.id()) && !excused.contains(r.id())) bus(out, r, r.name() + (morning ? " did not get on the school bus this morning" : " is not on the bus home today"), "Your child is not on the school bus");
            if (!on.contains(r.id()) || !reached) continue;
            if (morning && arrived) bus(out, r, "The bus with " + r.name() + " has reached the school", "The bus has reached the school");
            if (!morning && r.stop() > was && r.stop() <= at) bus(out, r, "The bus has reached the stop of " + r.name(), "The bus has reached your stop");
        }
        if (!running || !moved || at < 0 || at >= times.size()) return;
        int late = minutesLate(w, times.get(at)), limit = setting(w, "transport_rules").path("late").asInt(10);
        if (late < limit || late > NOT_A_DELAY || !once(w, "late|" + now.id())) return;
        for (Rider r : riders) if (r.stop() > at && !off.contains(r.id())) bus(out, r, "The school bus is running about " + late + " minutes late", "The school bus is running late");
    }

    private static void bus(List<Alert> out, Rider r, String text, String locked) { out.add(new Alert("parent", EVERYONE, r.id(), "", text, "transport", "bus", locked)); }

    /** Children whose parents already know that they do not come today. */
    private static Set<String> excused(Who w, boolean morning) {
        Set<String> out = new HashSet<>();
        Object school = w.user.schoolId(), today = w.db.today();
        w.db.raw("SELECT student_id FROM student_leave WHERE school_id = ? AND deleted = FALSE AND status = 'Approved' AND from_on <= ? AND to_on >= ?", school, today, today).forEach(r -> out.add((String) r.get("student_id")));
        if (!morning) w.db.raw("SELECT student_id FROM bus_absence WHERE school_id = ? AND deleted = FALSE AND day = ?", school, today).forEach(r -> out.add((String) r.get("student_id")));
        return out;
    }

    private static int minutesLate(Who w, String time) {
        try {
            return (int) Duration.between(LocalTime.parse(time), w.db.now().toLocalTime()).toMinutes();
        } catch (DateTimeParseException e) {
            return 0; // this stop has no time
        }
    }

    /** True the first time only. All changes of a school wait for each other, so two people cannot both be first. */
    private static boolean once(Who w, String id) {
        if (w.db.count("SELECT COUNT(*) FROM sent_once WHERE school_id = ? AND id = ?", w.user.schoolId(), id) > 0) return false;
        return w.db.update("INSERT INTO sent_once (school_id, id, sent_on) VALUES (?, ?, ?)", w.user.schoolId(), id, w.db.today()) == 1;
    }

    private JsonNode setting(Who w, String id) {
        String content = one(w, "SELECT content AS v FROM setting WHERE school_id = ? AND id = ? AND deleted = FALSE", id);
        return content == null || content.isEmpty() ? json.createObjectNode() : json.readTree(content);
    }
    private Set<String> ids(Row r, String column) {
        Set<String> out = new HashSet<>();
        if (r != null && r.get(column) instanceof String s && !s.isEmpty()) for (JsonNode id : json.readTree(s)) out.add(id.asString(""));
        return out;
    }
    private static boolean yes(Row r, String column) { return r.get(column) instanceof Number n ? n.intValue() != 0 : Boolean.TRUE.equals(r.get(column)); }
    private static boolean coming(Who w, Row r) { return r.get("day") instanceof LocalDate d && !d.isBefore(w.db.today()); }

    // ----------------------------------------------------------------

    private static void family(List<Alert> out, Who w, String student, String text, String page, String icon) {
        out.add(person("student", student, text, page, icon));
        out.add(person("parent", student, text, page, icon));
    }
    private static Alert to(String portal, List<String> audience, String text, String page, String icon) { return new Alert(portal, audience, "", "", text, page, icon); }
    private static Alert person(String portal, String person, String text, String page, String icon) { return new Alert(portal, EVERYONE, person, "", text, page, icon); }

    private JsonNode read(Row r) { return r != null && r.get("marks") instanceof String s ? json.readTree(s) : json.createObjectNode(); }
    private static String day(Row r, String column) { return r.get(column) instanceof LocalDate d ? DAY.format(d) : ""; }
    private static String first(String name) { return name.split(" ")[0]; }
    private static String name(Who w, String table, String id) { return one(w, "SELECT " + (table.equals("book") ? "title" : "name") + " AS v FROM " + table + " WHERE school_id = ? AND id = ?", id); }
    private static String one(Who w, String sql, String id) {
        return w.db.raw(sql, w.user.schoolId(), id).stream().findFirst().map((Map<String, Object> r) -> (String) r.get("v")).orElse("");
    }
}
