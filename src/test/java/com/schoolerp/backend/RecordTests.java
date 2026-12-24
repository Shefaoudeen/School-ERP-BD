package com.schoolerp.backend;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A new school, set up through the API as real people would, and what each of them may see and change. */
class RecordTests extends ApiTest {
    private final String today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString();
    private String it, office, hr, principal, management, teacher, otherTeacher, parent, student, accountant, financeAdmin, librarian, facilities;

    @BeforeAll
    void school() {
        String made = call(platform(), "POST", "/schools", 201, "{'code':'%s','name':'Test School','username':'%s','adminName':'Ravi'}", unique("S"), unique("it."));
        it = firstLogin(read(made, "$.username"), read(made, "$.temporaryPassword"));
        office = login("administration", "administrator", "'name':'Office'");
        hr = login("hr", "manager", "'name':'Hema'");
        principal = login("principal", "principal", "'name':'Priya'");
        management = login("principal", "management", "'name':'Manoj'");
        accountant = login("finance", "accountant", "'name':'Arun'");
        financeAdmin = login("finance", "admin", "'name':'Farah'");
        librarian = login("library", "librarian", "'name':'Latha'");
        facilities = login("facilities", "store", "'name':'Kiran'");
        save(hr, 200, add("staff", "T1", "'name':'Kavitha','department':'English','status':'Active'"), add("staff", "T2", "'name':'Imran','department':'Maths','status':'Active'"));
        save(office, 200, add("school_class", "7B", "'room':'12','teacher_id':'T1'"), add("school_class", "5A", "'room':'4','teacher_id':'T2'"),
            add("student", "7B-1", "'name':'Ananya','class_id':'7B','roll':1,'admission_no':'A1','parent_name':'Suresh','phone':'9000000001','address':'Home','status':'Active'"),
            add("student", "7B-2", "'name':'Bala','class_id':'7B','roll':2,'admission_no':'A2','parent_name':'Devi','phone':'9000000002','address':'Secret street','status':'Active'"),
            add("student", "5A-1", "'name':'Charu','class_id':'5A','roll':1,'admission_no':'A3','parent_name':'Suresh','phone':'9000000001','status':'Active'"));
        teacher = login("teacher", "classteacher", "'staffId':'T1'");
        otherTeacher = login("teacher", "subjectteacher", "'staffId':'T2'");
        student = login("student", "student", "'studentId':'7B-1'");
        parent = login("parent", "parent", "'name':'Suresh','children':['7B-1','5A-1']");
    }

    private String login(String portal, String position, String more) {
        String made = call(it, "POST", "/logins", 201, "{'portal':'%s','position':'%s','username':'%s',%s}", portal, position, unique("u."), more);
        return firstLogin(read(made, "$.username"), read(made, "$.temporaryPassword"));
    }

    private static String add(String kind, String id, String set) { return "{'kind':'" + kind + "','id':'" + id + "','set':{" + set + "}}"; }
    private static String change(String kind, String id, int version, String set) { return "{'kind':'" + kind + "','id':'" + id + "','version':" + version + ",'set':{" + set + "}}"; }
    private static String remove(String kind, String id, int version) { return "{'kind':'" + kind + "','id':'" + id + "','version':" + version + ",'delete':true}"; }
    private String save(String token, int status, String... changes) { return call(token, "POST", "/records", status, "{'changes':[" + String.join(",", changes).replace("%", "%%") + "]}"); }

    private Map<String, Object> one(String token, String kind, String id) {
        List<Map<String, Object>> rows = rows(token, kind);
        return rows.stream().filter(r -> r.get("id").equals(id)).findFirst().orElse(null);
    }
    private int version(String token, String kind, String id) { return ((Number) one(token, kind, id).get("version")).intValue(); }
    private List<Map<String, Object>> rows(String token, String kind) {
        Map<String, Object> all = read(get(token, "/records"), "$.records");
        @SuppressWarnings("unchecked") var rows = (List<Map<String, Object>>) all.getOrDefault(kind, List.of());
        return rows;
    }

    @Test
    void familiesSeeOnlyTheirOwnChildrenInFull() {
        assertEquals("Home", one(parent, "student", "7B-1").get("address"));
        assertEquals("Charu", one(parent, "student", "5A-1").get("name"));
        var classmate = one(parent, "student", "7B-2");
        assertEquals("Bala", classmate.get("name"));
        assertFalse(classmate.containsKey("address") || classmate.containsKey("phone"));
        assertEquals(null, one(student, "student", "5A-1"));
        assertTrue(rows(parent, "salary").isEmpty() && rows(parent, "invoice").isEmpty());
        save(parent, 403, change("student", "7B-2", version(office, "student", "7B-2"), "'phone':'1'"));
        save(student, 403, change("student", "7B-1", version(student, "student", "7B-1"), "'name':'Me'"));
    }

    @Test
    void theClassTeacherMarksAttendanceAndTheParentHearsAboutIt() {
        String id = "7B|" + today;
        String sheet = "'class_id':'7B','day':'" + today + "','marks':{'7B-1':'A','7B-2':'P'}";
        save(otherTeacher, 403, add("attendance", id, sheet));
        save(teacher, 200, add("attendance", id, sheet));
        save(teacher, 422, add("attendance", "7B|x", "'class_id':'7B','day':'" + LocalDate.now().plusDays(3) + "','marks':{}"));
        assertEquals(Map.of("7B-1", "A"), one(parent, "attendance", id).get("marks"));
        assertTrue(rows(parent, "notice").stream().anyMatch(n -> n.get("text").toString().contains("Ananya is marked absent")));
        assertTrue(rows(student, "notice").stream().noneMatch(n -> n.get("text").toString().contains("absent")));
        assertTrue(rows(otherTeacher, "attendance").isEmpty());
    }

    @Test
    void twoPeopleCannotOverwriteEachOther() {
        save(office, 200, add("school_event", "E1", "'title':'Sports day','day':'" + today + "'"));
        save(principal, 200, change("school_event", "E1", 1, "'title':'Annual day'"));
        String answer = save(office, 409, change("school_event", "E1", 1, "'title':'Old'"));
        assertEquals("CHANGED", read(answer, "$.error.code"));
        save(office, 200, remove("school_event", "E1", 2));
        save(office, 200, add("school_event", "E1", "'title':'Back again','day':'" + today + "'"));
        assertEquals("Back again", one(parent, "school_event", "E1").get("title"));
    }

    @Test
    void allChangesAreSavedOrNone() {
        save(office, 403, add("school_event", "E9", "'title':'Trip','day':'" + today + "'"), add("salary", "T1", "'basic':1"));
        assertEquals(null, one(office, "school_event", "E9"));
        save(office, 422, add("school_event", "E9", "'nothing':'x'"));
        save(office, 422, add("school_event", "E9", "'day':'yesterday'"));
    }

    @Test
    void onlyNewsIsSentAfterTheFirstLoad() {
        int seq = read(get(office, "/records"), "$.seq");
        save(office, 200, add("school_event", "E5", "'title':'Exam','day':'" + today + "'"));
        String news = get(parent, "/records?since=" + seq);
        assertEquals(List.of("E5"), read(news, "$.records.school_event[*].id"));
        assertFalse(((Map<?, ?>) read(news, "$.records")).containsKey("student"));
        save(office, 200, remove("school_event", "E5", 1));
        assertEquals(List.of(true), read(get(parent, "/records?since=" + (seq + 1)), "$.records.school_event[*].deleted"));
    }

    @Test
    void receiptsMustAddUpAndStay() {
        save(accountant, 200, add("invoice", "I1", "'student_id':'7B-1','title':'Term 1','items':[['Tuition',500]],'paid':0,'due_on':'" + today + "'"));
        save(accountant, 422, add("receipt", "R1", "'student_id':'7B-1','amount':500,'day':'" + today + "','bill_lines':[['I1',400]]"));
        save(accountant, 200, add("receipt", "R1", "'student_id':'7B-1','amount':500,'day':'" + today + "','bill_lines':[['I1',500]],'status':'Paid'"));
        save(accountant, 422, change("receipt", "R1", 1, "'amount':900,'bill_lines':[['I1',900]]"));
        save(accountant, 403, change("receipt", "R1", 1, "'status':'Cancelled'"));
        save(financeAdmin, 200, change("receipt", "R1", 1, "'status':'Cancelled'"));
        save(parent, 403, change("invoice", "I1", 1, "'paid':500"));
        save(parent, 403, add("receipt", "R2", "'student_id':'7B-1','amount':1,'bill_lines':[['I1',1]]"));
        assertEquals(1, rows(parent, "invoice").size());
        assertTrue(rows(student, "invoice").isEmpty());
    }

    @Test
    void leaveIsDecidedByTheRightPersonOnce() {
        String leave = "'staff_id':'T1','type':'Casual leave','from_on':'" + today + "','to_on':'" + today + "','status':'Waiting'";
        save(teacher, 403, add("staff_leave", "L1", leave.replace("T1", "T2")));
        save(teacher, 422, add("staff_leave", "L1", leave.replace("Waiting", "Approved")));
        save(teacher, 200, add("staff_leave", "L1", leave));
        assertTrue(rows(otherTeacher, "staff_leave").isEmpty());
        save(principal, 200, change("staff_leave", "L1", 1, "'status':'Approved'"));
        save(teacher, 422, remove("staff_leave", "L1", 2));
        assertTrue(rows(teacher, "notice").stream().anyMatch(n -> n.get("text").toString().contains("is approved")));
    }

    @Test
    void marksReachTheFamilyOnlyAfterTheResultIsPublished() {
        String controller = login("examination", "controller", "'name':'Chitra'"), head = login("academics", "academichead", "'name':'Anil'");
        save(head, 200, add("allocation", "7B|English", "'class_id':'7B','subject':'English','staff_id':'T1'"));
        save(controller, 200, add("exam", "X1", "'name':'Unit Test 1'"));
        String sheet = "'exam_id':'X1','class_id':'7B','subject':'English','status':'Submitted','marks':{'7B-1':[40],'7B-2':[30]}";
        save(otherTeacher, 403, add("mark_sheet", "X1|7B|English", sheet));
        save(teacher, 403, add("mark_sheet", "X1|7B|English", sheet.replace("Submitted", "Approved")));
        save(teacher, 200, add("mark_sheet", "X1|7B|English", sheet));
        save(teacher, 422, change("mark_sheet", "X1|7B|English", 1, "'marks':{'7B-1':[50]}"));
        assertTrue(rows(parent, "mark_sheet").isEmpty());
        save(controller, 200, add("exam_result", "X1|7B", "'exam_id':'X1','class_id':'7B','published':'" + today + "'"));
        assertEquals(Map.of("7B-1", List.of(40)), one(parent, "mark_sheet", "X1|7B|English").get("marks"));
    }

    @Test
    void theLastCopyOfABookIsLentOnce() {
        save(librarian, 200, add("book", "B1", "'title':'Malgudi Days','copies':1"));
        save(librarian, 200, add("book_loan", "BL1", "'book_id':'B1','member_id':'7B-1','due_on':'" + today + "'"));
        save(librarian, 409, add("book_loan", "BL2", "'book_id':'B1','member_id':'7B-2','due_on':'" + today + "'"));
        save(student, 200, change("book_loan", "BL1", 1, "'due_on':'" + LocalDate.now().plusDays(7) + "','renewals':1"));
        save(student, 422, change("book_loan", "BL1", 2, "'due_on':'" + LocalDate.now().plusDays(14) + "','renewals':2"));
    }

    @Test
    void purchasesAreApprovedByThePrincipalNotTheStore() {
        save(facilities, 200, add("stock_item", "S1", "'name':'Chalk','quantity':5"), add("purchase_order", "P1", "'item_id':'S1','quantity':10,'status':'Requested'"));
        save(facilities, 403, change("purchase_order", "P1", 1, "'status':'Approved'"));
        save(management, 200, change("purchase_order", "P1", 1, "'status':'Approved'"));
        assertTrue(rows(facilities, "notice").stream().anyMatch(n -> n.get("text").toString().contains("Chalk is approved")));
    }

    @Test
    void phonesStaySignedInLonger() {
        String username = unique("p."), made = call(it, "POST", "/logins", 201, "{'portal':'gate','position':'guard','username':'%s','name':'Mani'}", username);
        firstLogin(username, read(made, "$.temporaryPassword"));
        LocalDate web = LocalDate.parse(until(username, false)), phone = LocalDate.parse(until(username, true));
        assertTrue(!web.isAfter(LocalDate.now().plusDays(1)));
        assertTrue(phone.isAfter(LocalDate.now().plusDays(28)));
    }
    private String until(String username, boolean phone) {
        return ApiTest.<String>read(call(null, "POST", "/auth/login", 200, "{'username':'%s','password':'%s','phone':%s}", username, PASSWORD, phone), "$.expiresAt").substring(0, 10);
    }

    @Test
    void usernamesAreListedOnlyWhileTesting() {
        assertEquals("[]", call(null, "GET", "/auth/usernames", 200, null));
        var testing = new com.schoolerp.backend.security.AuthService(db, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(4), 8, 30, true).usernames();
        assertTrue(testing.stream().anyMatch(u -> "platform".equals(u.get("username"))));
        assertEquals(java.util.Set.of("portal", "position", "username"), testing.get(0).keySet());
    }

    @Test
    void newLoginsGetShortUsernames() {
        String first = read(call(it, "POST", "/logins", 201, "{'portal':'gate','position':'guard','name':'Dr. K. Zubinda Rao'}"), "$.username");
        String second = read(call(it, "POST", "/logins", 201, "{'portal':'gate','position':'guard','name':'Zubinda Iyer'}"), "$.username");
        assertEquals("zubinda", first);
        assertEquals("zubinda2", second);
    }

    @Test
    void loginsAreLookedAfterByTheItAdministratorAlone() {
        call(office, "GET", "/logins", 403, null);
        String made = call(it, "POST", "/logins", 201, "{'portal':'gate','position':'guard','name':'Mani'}");
        long id = id(made);
        String token = firstLogin(read(made, "$.username"), read(made, "$.temporaryPassword"));
        call(it, "PUT", "/logins/" + id + "/active", 200, "{'active':false}");
        call(token, "GET", "/records", 401, null);
        assertEquals("SUSPENDED", read(call(null, "POST", "/auth/login", 403, "{'username':'%s','password':'%s'}", read(made, "$.username"), PASSWORD), "$.error.code"));
        call(it, "POST", "/logins", 422, "{'portal':'gate','position':'boss','name':'X'}");
        call(it, "POST", "/logins", 422, "{'portal':'parent','position':'parent','name':'X'}");
        call(platform(), "GET", "/records", 403, null);
        List<Object> logins = read(call(it, "POST", "/logins/for-class", 201, "{'classId':'7B'}"), "$");
        assertEquals(2, logins.size()); // only Bala and Bala's parent have none
    }

    @Test
    void schoolsNeverSeeEachOther() {
        String made = call(platform(), "POST", "/schools", 201, "{'code':'%s','name':'Other','username':'%s','adminName':'Uma'}", unique("O"), unique("it."));
        String other = firstLogin(read(made, "$.username"), read(made, "$.temporaryPassword"));
        assertTrue(rows(other, "student").isEmpty() && rows(other, "staff").isEmpty());
        save(other, 409, change("student", "7B-1", 1, "'phone':'1'"));
    }

    @Test
    void aNewSchoolStartsWithRulesAndASchoolYear() {
        @SuppressWarnings("unchecked") var school = (Map<String, Object>) one(office, "setting", "school").get("content");
        @SuppressWarnings("unchecked") var year = (Map<String, Object>) school.get("year");
        assertTrue(year.get("from").toString().compareTo(today) <= 0 && year.get("to").toString().compareTo(today) >= 0);
        for (String id : List.of("grading", "school_rules", "delegation", "fee_rules", "library_rules", "leave_rules", "places", "permissions"))
            assertFalse(one(office, "setting", id) == null, id);
    }

    @Test
    void aGuardianDoesNotSeeMarksFeesOrMessages() {
        String guardian = login("parent", "guardian", "'name':'Uncle','children':['7B-1']");
        save(accountant, 200, add("invoice", "G1", "'student_id':'7B-1','title':'Trip','items':[['Trip',10]],'paid':0,'due_on':'" + today + "'"));
        assertEquals("Ananya", one(guardian, "student", "7B-1").get("name"));
        for (String kind : List.of("invoice", "receipt", "mark_sheet", "message_thread", "fee_rate")) assertTrue(rows(guardian, kind).isEmpty(), kind);
        save(guardian, 403, add("student_leave", "GL", "'student_id':'7B-1','from_on':'" + today + "','to_on':'" + today + "','status':'Pending'"));
        List<Map<String, Object>> children = read(get(guardian, "/auth/me"), "$.children");
        assertEquals(1, children.size());
    }

    @Test
    void approvalsCanBeHandedOverForSomeDays() {
        String vice = login("principal", "viceprincipal", "'name':'Vani'"), campus = login("principal", "campushead", "'name':'Cyril'");
        save(accountant, 200, add("fee_concession", "C1", "'student_id':'7B-1','amount':4000,'status':'With the Principal'"), add("fee_concession", "C2", "'student_id':'7B-2','amount':4000,'status':'With the Principal'"),
            add("fee_concession", "C3", "'student_id':'7B-2','amount':9000,'status':'With the Principal'"));
        assertTrue(rows(vice, "fee_concession").isEmpty());
        save(vice, 403, change("fee_concession", "C1", 1, "'status':'Approved'"));
        String hand = "'content':{'on':true,'to':'Vice-Principal','f':'" + today + "','t':'" + today + "','k':['conc']}";
        save(vice, 403, change("setting", "delegation", version(vice, "setting", "delegation"), hand));
        save(principal, 200, change("setting", "delegation", version(principal, "setting", "delegation"), hand));
        save(vice, 200, change("fee_concession", "C1", 1, "'status':'Approved'"));
        save(vice, 403, change("fee_concession", "C3", 1, "'status':'Approved'")); // above the Principal's own limit
        save(management, 200, change("fee_concession", "C3", 1, "'status':'Approved'"));
        save(principal, 200, change("setting", "delegation", version(principal, "setting", "delegation"), hand.replace("true", "false")));
        save(vice, 403, change("fee_concession", "C2", 1, "'status':'Approved'"));
        assertEquals(3, rows(campus, "fee_concession").size());
    }

    @Test
    void largePurchasesNeedTheManagement() {
        save(facilities, 200, add("stock_item", "S9", "'name':'Projector','quantity':0,'price':30000"), add("purchase_order", "P9", "'item_id':'S9','quantity':1,'status':'Requested'"));
        save(principal, 403, change("purchase_order", "P9", 1, "'status':'Approved'"));
        save(management, 200, change("purchase_order", "P9", 1, "'status':'Approved'"));
    }

    @Test
    void admissionsAddsOnlyChildrenOfTheNextSession() {
        String admissions = login("admissions", "admissionhead", "'name':'Fara'");
        save(admissions, 403, add("student", "N1", "'name':'New','status':'Active'"));
        save(admissions, 200, add("student", "N2", "'name':'New','grade':'5','status':'Joining'"));
        save(admissions, 403, change("student", "N2", 1, "'name':'Other'"));
        save(admissions, 200, remove("student", "N2", 1));
        save(admissions, 403, remove("student", "5A-1", version(admissions, "student", "5A-1")));
    }

    @Test
    void aMessageReachesOnlyThePeopleItIsFor() {
        save(principal, 200, add("sent_message", "M1", "'recipient':'Parents','people':['7B-1'],'body':'Please meet me on Friday'"));
        assertTrue(rows(parent, "notice").stream().anyMatch(n -> n.get("text").toString().contains("meet me on Friday")));
        assertTrue(rows(student, "notice").stream().noneMatch(n -> n.get("text").toString().contains("meet me on Friday")));
        assertTrue(rows(teacher, "notice").stream().noneMatch(n -> n.get("text").toString().contains("meet me on Friday")));
    }

    @Test
    void aHostelRoomNeverTakesMoreStudentsThanBeds() {
        String warden = login("hostel", "warden", "'name':'Joseph'"), assistant = login("hostel", "assistant", "'name':'Asha'");
        save(assistant, 403, add("hostel_room", "A1", "'block':'A','beds':1,'status':'Open'"));
        save(warden, 200, add("hostel_room", "A1", "'block':'A','beds':1,'status':'Open'"), add("hostel_room", "A2", "'block':'A','beds':1,'status':'Open'"));
        String stay = "'student_id':'7B-1','room_id':'A1','from_on':'" + today + "','status':'Staying'";
        save(warden, 200, add("hostel_stay", "H1", stay));
        save(warden, 422, add("hostel_stay", "H2", stay.replace("A1", "A2")));
        save(warden, 422, add("hostel_stay", "H2", stay.replace("7B-1", "7B-2")));
        save(warden, 200, add("hostel_stay", "H2", stay.replace("7B-1", "7B-2").replace("A1", "A2")));
        String leave = "'student_id':'7B-1','from_on':'" + today + "','to_on':'" + today + "','status':'Waiting'";
        save(parent, 200, add("hostel_leave", "HL", leave));
        save(parent, 403, add("hostel_leave", "HL2", leave.replace("7B-1", "7B-2")));
        assertTrue(rows(warden, "notice").stream().anyMatch(n -> n.get("text").toString().contains("Ananya")));
        save(assistant, 403, change("hostel_leave", "HL", 1, "'status':'Approved'"));
        save(warden, 200, change("hostel_leave", "HL", 1, "'status':'Approved'"));
        save(parent, 422, remove("hostel_leave", "HL", 2));
    }

    @Test
    void thePlatformOwnerCanGiveASchoolItsLoginBack() {
        String made = call(platform(), "POST", "/schools", 201, "{'code':'%s','name':'Lost','username':'%s','adminName':'Uma'}", unique("L"), unique("it."));
        String username = read(made, "$.username");
        long school = db.count("SELECT school_id FROM user_account WHERE username = ?", username);
        call(it, "GET", "/schools/" + school + "/admins", 403, null);
        int login = read(call(platform(), "GET", "/schools/" + school + "/admins", 200, null), "$[0].id");
        call(it, "POST", "/schools/" + school + "/admins/" + login + "/reset-password", 403, null);
        String reset = call(platform(), "POST", "/schools/" + school + "/admins/" + login + "/reset-password", 200, null);
        firstLogin(username, read(reset, "$.temporaryPassword"));
    }
}
