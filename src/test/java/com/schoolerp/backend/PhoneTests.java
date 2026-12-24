package com.schoolerp.backend;

import com.schoolerp.backend.push.PhonePush;
import com.schoolerp.backend.records.FeeReminders;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which phones hear about what. A small server stands in for Expo. */
class PhoneTests extends ApiTest {
    private static final BlockingQueue<String> SENT = new LinkedBlockingQueue<>();
    private static final HttpServer EXPO = expo();
    private static volatile String refuse = "";
    private static volatile int failures;

    private static HttpServer expo() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            s.createContext("/send", x -> {
                String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (failures > 0) { failures--; x.sendResponseHeaders(503, -1); x.close(); return; }
                List<String> to = read(body, "$[*].to");
                byte[] answer = ("{\"data\":[" + String.join(",", to.stream().map(t -> t.equals(refuse)
                    ? "{\"status\":\"error\",\"message\":\"gone\",\"details\":{\"error\":\"DeviceNotRegistered\"}}" : "{\"status\":\"ok\",\"id\":\"" + t + "\"}").toList()) + "]}").getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, answer.length);
                x.getResponseBody().write(answer);
                x.close();
                SENT.add(body);
            });
            s.createContext("/getReceipts", x -> {
                byte[] answer = ("{\"data\":{\"" + at("student") + "\":{\"status\":\"error\",\"message\":\"gone\",\"details\":{\"error\":\"DeviceNotRegistered\"}},\"" + at("parent") + "\":{\"status\":\"ok\"}}}").getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, answer.length);
                x.getResponseBody().write(answer);
                x.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void address(DynamicPropertyRegistry r) { r.add("schoolerp.push-url", () -> "http://localhost:" + EXPO.getAddress().getPort()); }

    @AfterAll
    static void close() { EXPO.stop(0); }

    @Autowired PhonePush push;
    @Autowired FeeReminders fees;
    private String it, office, teacher, parent, otherParent, student, principal, vice;

    @BeforeAll
    void school() {
        String made = call(platform(), "POST", "/schools", 201, "{'code':'%s','name':'Phone School','username':'%s','adminName':'Ravi'}", unique("S"), unique("it."));
        it = firstLogin(read(made, "$.username"), read(made, "$.temporaryPassword"));
        office = person("administration", "administrator", "'name':'Office'");
        String hr = person("hr", "manager", "'name':'Hema'");
        save(hr, "{'kind':'staff','id':'T1','set':{'name':'Kavitha','department':'English','status':'Active'}}");
        save(office, "{'kind':'school_class','id':'7B','set':{'room':'12','teacher_id':'T1'}}", "{'kind':'school_class','id':'5A','set':{'room':'4'}}",
            "{'kind':'student','id':'7B-1','set':{'name':'Ananya','class_id':'7B','roll':1,'admission_no':'A1','status':'Active'}}",
            "{'kind':'student','id':'5A-1','set':{'name':'Charu','class_id':'5A','roll':1,'admission_no':'A2','status':'Active'}}");
        teacher = person("teacher", "classteacher", "'staffId':'T1'");
        student = person("student", "student", "'studentId':'7B-1'");
        parent = person("parent", "parent", "'name':'Suresh','children':['7B-1']");
        otherParent = person("parent", "parent", "'name':'Devi','children':['5A-1']");
        principal = person("principal", "principal", "'name':'Priya'");
        vice = person("principal", "management", "'name':'Manoj'");
    }

    @BeforeEach
    void phones() {
        phone(teacher, "teacher"); phone(student, "student"); phone(parent, "parent"); phone(otherParent, "other"); phone(principal, "principal"); phone(vice, "management");
        quiet("00:00", "00:00");
        SENT.clear();
        refuse = "";
    }

    private String person(String portal, String position, String more) {
        String made = call(it, "POST", "/logins", 201, "{'portal':'%s','position':'%s','username':'%s',%s}", portal, position, unique("p."), more);
        return firstLogin(read(made, "$.username"), read(made, "$.temporaryPassword"));
    }
    private void save(String token, String... changes) { call(token, "POST", "/records", 200, "{'changes':[" + String.join(",", changes) + "]}"); }
    private static String at(String name) { return "ExponentPushToken[" + name + "]"; }
    private void phone(String token, String name) { call(token, "PUT", "/auth/phone", 200, "{'address':'%s'}", at(name)); }
    private long kept(String name) { return db.count("SELECT COUNT(*) FROM auth_token WHERE phone_address = ?", at(name)); }

    /** What was sent for the next change: address -> page. */
    private Map<String, String> next() {
        try {
            String body = SENT.poll(15, TimeUnit.SECONDS);
            assertTrue(body != null, "Nothing was sent");
            List<Map<String, Object>> all = read(body, "$");
            Map<String, String> out = new java.util.TreeMap<>();
            all.forEach(m -> out.put((String) m.get("to"), (String) ((Map<?, ?>) m.get("data")).get("page")));
            last = body;
            return out;
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
    private Long schoolId() { return db.count("SELECT u.school_id FROM auth_token t JOIN user_account u ON u.id = t.user_id WHERE t.phone_address = ?", at("teacher")); }
    private void quiet(String from, String to) { db.update("UPDATE setting SET content = ? WHERE school_id = ? AND id = 'notification_rules'", "{\"quiet_from\":\"" + from + "\",\"quiet_to\":\"" + to + "\",\"fee_days\":3}", schoolId()); }
    private String clock(int minutesAgo) { return db.now().minusMinutes(minutesAgo).toLocalTime().toString().substring(0, 5); }
    private String last;
    private void silent() throws InterruptedException { assertNull(SENT.poll(700, TimeUnit.MILLISECONDS)); }

    private void announce(String to) {
        save(office, "{'kind':'circular','id':'" + unique("C") + "','set':{'title':'Private title','body':'Text','audience':['" + to + "'],'status':'Draft'}}");
        List<String> ids = read(get(office, "/records"), "$.records.circular[?(@.status=='Draft')].id");
        save(principal, "{'kind':'circular','id':'" + ids.getFirst() + "','version':1,'set':{'status':'Published'}}");
    }

    @Test
    void onlyThePeopleOfTheNoticeHearAboutItAndNothingPrivateIsShown() {
        announce("7B");
        assertEquals(Map.of(at("parent"), "announcements", at("student"), "announcements"), next());
        assertFalse(last.contains("Private title"), last);
        assertTrue(last.contains("Phone School") && last.contains("There is a new announcement"), last);
    }

    @Test
    void aNoticeForOnePositionDoesNotReachTheOthers() {
        save(teacher, "{'kind':'staff_leave','id':'" + unique("L") + "','set':{'staff_id':'T1','type':'Casual','from_on':'2099-01-05','to_on':'2099-01-05','reason':'Family','status':'Waiting'}}");
        assertEquals(Map.of(at("principal"), "approvals"), next());
    }

    @Test
    void signingOutOrSwitchingOffStopsIt() throws InterruptedException {
        call(parent, "PUT", "/auth/phone", 200, "{'address':null}");
        assertEquals(0, kept("parent"));
        String name = unique("u.");
        String made = call(it, "POST", "/logins", 201, "{'portal':'parent','position':'parent','username':'%s','name':'Mala','children':['7B-1']}", name);
        String second = firstLogin(name, read(made, "$.temporaryPassword"));
        phone(second, "second");
        call(second, "POST", "/auth/logout", 200, "{}");
        assertEquals(0, kept("second"));
        announce("7B");
        assertEquals(Map.of(at("student"), "announcements"), next());
        silent();
    }

    @Test
    void aPhoneBelongsToWhoSignedInLast() {
        phone(otherParent, "parent");
        assertEquals(1, kept("parent"));
        announce("7B");
        assertEquals(Map.of(at("student"), "announcements"), next());
    }

    @Test
    void aPhoneWithoutTheAppIsForgottenAndAShortFailureIsTriedAgain() throws InterruptedException {
        refuse = at("parent");
        failures = 1;
        announce("7B");
        assertEquals(2, next().size());
        for (int i = 0; i < 50 && kept("parent") > 0; i++) Thread.sleep(50);
        assertEquals(0, kept("parent"));
        assertEquals(1, kept("student"));
    }

    @Test
    void aPhoneThatGoogleNoLongerKnowsIsForgottenLater() throws InterruptedException {
        announce("7B");
        next();
        for (int i = 0; i < 50 && kept("student") > 0; i++) {
            Thread.sleep(50); // the answer to the first message is read beside this test
            push.checkReceipts(db.now().plusMinutes(1));
        }
        assertEquals(0, kept("student"));
        assertEquals(1, kept("parent"));
    }

    @Test
    void inQuietHoursOnlyUrgentNewsRingsAndTheRestComesInTheMorning() throws InterruptedException {
        quiet(clock(60), clock(-60));
        announce("7B");
        silent();
        save(teacher, "{'kind':'attendance','id':'" + db.today() + "|7B','set':{'day':'" + db.today() + "','class_id':'7B','marks':{'7B-1':'A'}}}");
        assertEquals(Map.of(at("parent"), "attendance"), next());
        push.sendWaiting(db.now());
        silent();
        announce("7B");
        Thread.sleep(300); // put aside beside this test
        push.sendWaiting(db.now().plusHours(2));
        assertEquals(Map.of(at("parent"), "announcements", at("student"), "announcements"), next());
        push.sendWaiting(db.now().plusHours(2));
        silent();
    }

    @Test
    void announcementsForAllStaffAndNewsInTheCalendarReachThem() throws InterruptedException {
        announce("All staff");
        assertEquals(Map.of(at("teacher"), "alerts"), next());
        assertFalse(last.contains("Private title"), last);
        String id = unique("V");
        save(office, "{'kind':'school_event','id':'" + id + "','set':{'day':'" + db.today().plusDays(9) + "','title':'Pongal','type':'Holiday'}}");
        assertEquals(Map.of(at("teacher"), "alerts", at("parent"), "calendar", at("other"), "calendar", at("student"), "calendar"), next());
        save(office, "{'kind':'school_event','id':'" + id + "','version':1,'set':{'details':'No classes'}}");
        silent();
    }

    @Test
    void parentsHearOnlyWhatTheBusCrewEntered() throws InterruptedException {
        String manager = person("transport", "manager", "'name':'Mani'"), route = unique("R"), trip = db.today() + "|" + route + "|am";
        save(manager, "{'kind':'bus_route','id':'" + route + "','set':{'name':'Route 1','stops':[{'id':'a','n':'Park','am':'" + clock(1) + "','pm':''},{'id':'b','n':'Lake','am':'" + clock(25) + "','pm':''},{'id':'c','n':'Hill','am':'" + clock(20) + "','pm':''}]}}");
        save(office, "{'kind':'bus_seat','id':'7B-1','set':{'student_id':'7B-1','route_id':'" + route + "','stop_id':'a'}}", "{'kind':'bus_seat','id':'5A-1','set':{'student_id':'5A-1','route_id':'" + route + "','stop_id':'c'}}");
        SENT.clear();
        save(manager, "{'kind':'trip','id':'" + trip + "','set':{'day':'" + db.today() + "','route_id':'" + route + "','leg':'am','status':'On the way','at_stop':0,'absent':[],'boarded':[]}}");
        silent(); // nobody is on the bus just because it started
        save(manager, "{'kind':'trip','id':'" + trip + "','version':1,'set':{'boarded':['7B-1','5A-1']}}");
        assertEquals(Map.of(at("parent"), "transport"), next()); // the bus has not been at the stop of the other child yet
        assertTrue(last.contains("Your child is on the school bus") && !last.contains("Ananya"), last);
        save(manager, "{'kind':'trip','id':'" + trip + "','version':2,'set':{'at_stop':1}}"); // 25 minutes late, and only one child still waits
        assertEquals(Map.of(at("other"), "transport"), next());
        assertTrue(last.contains("running late"), last);
        save(manager, "{'kind':'trip','id':'" + trip + "','version':3,'set':{'at_stop':2}}");
        silent(); // said once
        save(manager, "{'kind':'trip','id':'" + trip + "','version':4,'set':{'absent':['5A-1'],'boarded':['7B-1']}}");
        assertEquals(Map.of(at("other"), "transport"), next());
        assertTrue(last.contains("not on the school bus"), last);
        save(manager, "{'kind':'trip','id':'" + trip + "','version':5,'set':{'at_stop':3,'status':'Finished'}}");
        assertEquals(Map.of(at("parent"), "transport"), next());
        assertTrue(last.contains("reached the school"), last);
    }

    @Test
    void thePrincipalHearsAboutAnUnknownPersonAtTheGate() {
        String gate = person("gate", "guard", "'name':'Guna'");
        SENT.clear();
        save(gate, "{'kind':'incident','id':'" + unique("N") + "','set':{'day':'" + db.today() + "','at':600,'type':'Unknown person at pickup','student_id':'7B-1','details':'A man','level':'High','status':'Open'}}");
        assertEquals(Map.of(at("principal"), "alerts"), next());
        assertTrue(last.contains("Urgent") && !last.contains("Ananya"), last);
    }

    @Test
    void anExamTimetableIsNewsWhenItIsPublishedAndWhenItChanges() throws InterruptedException {
        String controller = person("examination", "controller", "'name':'Esha'"), exam = unique("X"), paper = unique("P");
        db.update("UPDATE student SET grade = 7 WHERE school_id = ? AND id = '7B-1'", schoolId());
        SENT.clear();
        save(controller, "{'kind':'exam','id':'" + exam + "','set':{'name':'Term 1','starts_on':'2099-01-05','ends_on':'2099-01-15'}}");
        save(controller, "{'kind':'exam_paper','id':'" + paper + "','set':{'exam_id':'" + exam + "','grade':7,'subject':'Maths','day':'2099-01-05','session':0,'minutes':60}}");
        silent(); // still being planned
        save(controller, "{'kind':'exam','id':'" + exam + "','version':1,'set':{'timetable_published':true}}");
        assertEquals(Map.of(at("parent"), "exams", at("student"), "exams"), next());
        save(controller, "{'kind':'exam_paper','id':'" + paper + "','version':1,'set':{'day':'2099-01-06'}}");
        assertEquals(Map.of(at("parent"), "exams", at("student"), "exams"), next());
        assertTrue(last.contains("has changed"), last);
    }

    @Test
    void feesThatAreDueSoonAreSaidOnceAndOnlyWhenSomethingIsLeftToPay() throws InterruptedException {
        for (String[] b : new String[][]{{"7B-1", "3", "0"}, {"5A-1", "3", "500"}, {"5A-1", "9", "0"}})
            db.update("INSERT INTO invoice (school_id, id, student_id, title, day, due_on, items, paid) VALUES (?, ?, ?, 'Term 2', ?, ?, '{\"Tuition\": 400, \"Bus\": 100}', ?)",
                schoolId(), unique("I"), b[0], db.today().minusDays(20), db.today().plusDays(Integer.parseInt(b[1])), Integer.parseInt(b[2]));
        fees.remind();
        assertEquals(Map.of(at("parent"), "fees"), next());
        assertFalse(last.contains("500") || last.contains("Ananya"), last);
        fees.remind();
        silent();
    }

    @Test
    void theAddressMustBeOne() {
        call(parent, "PUT", "/auth/phone", 422, "{'address':'https://example.com'}");
        call(null, "PUT", "/auth/phone", 401, "{'address':'%s'}", at("x"));
    }
}
