package com.schoolerp.backend.push;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.push.PhoneNews.Item;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Sends new notices to the phones of the people they are for, through Expo, which passes them to Google and Apple.
 * It works after the change is saved and beside the request, so a slow or failing service never holds up the school.
 * What is waiting here is lost when the server stops. The notice itself is always in the app.
 */
@Service
public class PhonePush {
    private static final Logger LOG = LoggerFactory.getLogger(PhonePush.class);
    private static final int AT_ONCE = 100, RECEIPTS_AT_ONCE = 1000, TRIES = 3; // the first two are limits of Expo

    /** The names a notice is addressed to, for the portals that are in the app. The same as in the roles.js of each portal. */
    private static final Map<String, String> ROLES = Map.ofEntries(
        Map.entry("parent:parent", "Parent"), Map.entry("parent:guardian", "Guardian"), Map.entry("student:student", "Student"),
        Map.entry("teacher:classteacher", "Class Teacher"), Map.entry("teacher:subjectteacher", "Subject Teacher"), Map.entry("teacher:hod", "Head of Department"),
        Map.entry("teacher:pe", "Physical Education Teacher"), Map.entry("teacher:assistant", "Teaching Assistant"),
        Map.entry("principal:management", "School Management"), Map.entry("principal:principal", "Principal"), Map.entry("principal:viceprincipal", "Vice-Principal"),
        Map.entry("principal:academics", "Academic Coordinator"), Map.entry("principal:campushead", "Campus Head"),
        Map.entry("gate:supervisor", "Security Supervisor"), Map.entry("gate:guard", "Security Staff"),
        Map.entry("employee:teaching", "Teaching Staff"), Map.entry("employee:nonteaching", "Non-teaching Staff"),
        Map.entry("transport:driver", "Driver"), Map.entry("transport:attendant", "Attendant"));

    /** What the locked screen shows. Names, marks and amounts are only shown inside the app. */
    private static final Map<String, String> TEXTS = Map.ofEntries(
        Map.entry("announcements", "There is a new announcement"), Map.entry("notices", "There is a new announcement"),
        Map.entry("messages", "You have a new message"), Map.entry("parents", "You have a new message from a parent"),
        Map.entry("homework", "There is news about homework"), Map.entry("assignments", "There is news about an assignment"),
        Map.entry("attendance", "There is news about attendance"), Map.entry("fees", "There is news about fees"),
        Map.entry("exams", "There is news about exams"), Map.entry("marks", "There is news about marks to enter"),
        Map.entry("transport", "There is news about the school bus"), Map.entry("leave", "There is news about leave"),
        Map.entry("approvals", "Something is waiting for your decision"), Map.entry("calendar", "The school calendar has changed"),
        Map.entry("library", "There is news from the library"), Map.entry("documents", "There is news about documents"),
        Map.entry("passes", "There is news about a gate pass"), Map.entry("timetable", "There is news about your timetable"),
        Map.entry("lessons", "There is news about your lessons"), Map.entry("payslips", "There is news about your payslip"));

    private record Phone(String address, Long account, String portal, String role, Set<String> keys, Set<String> students) { }
    private record Message(String to, String title, String body, String page) { }
    private record Ticket(String id, String address, LocalDateTime sentAt) { }

    private final Db db;
    private final ObjectMapper json;
    private final String url, accessToken;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(10_000),
        r -> Thread.ofPlatform().daemon().name("phone-push").unstarted(r), (job, pool) -> LOG.warn("Too many phone notifications are waiting. Some were left out"));
    private final Queue<Ticket> tickets = new ConcurrentLinkedQueue<>();

    PhonePush(Db db, ObjectMapper json, @Value("${schoolerp.push-url:}") String url, @Value("${schoolerp.push-token:}") String accessToken) {
        this.db = db;
        this.json = json;
        this.url = url.strip();
        this.accessToken = accessToken.strip();
    }

    @PreDestroy
    void stop() { worker.shutdownNow(); }

    @TransactionalEventListener
    void tell(PhoneNews news) {
        if (url.isEmpty()) return;
        worker.execute(() -> {
            try {
                List<Item> items = news.items().stream().filter(PhonePush::inApp).toList();
                LocalDateTime morning = items.stream().allMatch(Item::urgent) ? null : quietUntil(news.schoolId());
                if (morning != null) {
                    List<Item> later = items.stream().filter(i -> !i.urgent()).toList();
                    db.update("INSERT INTO phone_wait (school_id, by_user, items, send_at) VALUES (?, ?, ?, ?)", news.schoolId(), news.by(), json.writeValueAsString(later), morning);
                    items = items.stream().filter(Item::urgent).toList();
                }
                send(messages(new PhoneNews(news.schoolId(), news.by(), items)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                LOG.warn("Phone notifications could not be sent: {}", e.toString());
            }
        });
    }

    // ---------------------------------------------------------------- quiet hours

    /** When the quiet hours end if it is quiet now, or null. The school's setting "notification_rules" has the times. */
    private LocalDateTime quietUntil(Long school) {
        String rules = db.one("SELECT content FROM setting WHERE school_id = ? AND id = 'notification_rules' AND deleted = FALSE", school).map(r -> (String) r.get("content")).orElse("{}");
        try {
            JsonNode r = json.readTree(rules);
            LocalTime from = LocalTime.parse(r.path("quiet_from").asString("")), to = LocalTime.parse(r.path("quiet_to").asString(""));
            LocalDateTime now = db.now();
            LocalTime t = now.toLocalTime();
            boolean quiet = from.isBefore(to) ? !t.isBefore(from) && t.isBefore(to) : !from.equals(to) && (!t.isBefore(from) || t.isBefore(to));
            return quiet ? now.toLocalDate().plusDays(t.isBefore(to) ? 0 : 1).atTime(to) : null;
        } catch (DateTimeParseException e) {
            return null; // no quiet hours
        }
    }

    @Scheduled(initialDelay = 1, fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    void sendWaiting() { sendWaiting(db.now()); }

    /** What waited for the morning. Several notices about the same thing make one sound. */
    public void sendWaiting(LocalDateTime upTo) {
        if (url.isEmpty()) return;
        Map<Long, Set<Message>> bySchool = new HashMap<>();
        for (var r : db.raw("SELECT id, school_id, by_user, items FROM phone_wait WHERE send_at <= ? ORDER BY id", upTo)) {
            if (db.update("DELETE FROM phone_wait WHERE id = ?", r.get("id")) == 0) continue; // another server has it
            Long school = Db.id(r, "school_id");
            bySchool.computeIfAbsent(school, s -> new LinkedHashSet<>()).addAll(messages(new PhoneNews(school, Db.id(r, "by_user"), List.of(json.readValue((String) r.get("items"), Item[].class)))));
        }
        bySchool.values().forEach(all -> worker.execute(() -> {
            try {
                send(all);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                LOG.warn("Phone notifications could not be sent: {}", e.toString());
            }
        }));
    }

    // ---------------------------------------------------------------- who hears about it

    private static boolean inApp(Item i) { return ROLES.keySet().stream().anyMatch(r -> r.startsWith(i.portal() + ":")); }

    /** The same people who see the notice in the app: see "notice" in Kinds, and alerts in the app's PortalProvider. */
    private Set<Message> messages(PhoneNews news) {
        List<Item> items = news.items().stream().filter(PhonePush::inApp).toList();
        if (items.isEmpty()) return Set.of();
        Set<String> portals = new HashSet<>();
        items.forEach(i -> portals.add(i.portal()));
        Map<Long, Set<String>> children = new HashMap<>();
        if (portals.contains("parent")) for (var r : db.list("SELECT c.account_id AS a, c.student_id AS s FROM account_child c JOIN user_account u ON u.id = c.account_id WHERE u.school_id = ?", news.schoolId()))
            children.computeIfAbsent(Db.id(r, "a"), a -> new HashSet<>()).add((String) r.get("s"));
        List<Phone> phones = new ArrayList<>();
        String school = "";
        for (var r : db.list("SELECT t.phone_address, u.id, u.portal, u.position, u.staff_id, u.student_id, s.name AS school FROM auth_token t JOIN user_account u ON u.id = t.user_id JOIN school s ON s.id = u.school_id "
                + "WHERE u.school_id = ? AND t.phone_address IS NOT NULL AND t.expires_at > ? AND u.active = TRUE AND s.active = TRUE", news.schoolId(), db.now())) {
            Long id = Db.id(r, "id");
            String portal = (String) r.get("portal"), role = ROLES.get(portal + ":" + r.get("position")), staff = (String) r.get("staffId"), student = (String) r.get("studentId");
            if (role == null || !portals.contains(portal) || id.equals(news.by())) continue;
            school = (String) r.get("school");
            Set<String> students = student != null ? Set.of(student) : children.getOrDefault(id, Set.of());
            Set<String> keys = new HashSet<>(students);
            keys.add(staff != null ? staff : student != null ? student : "account-" + id);
            phones.add(new Phone((String) r.get("phoneAddress"), id, portal, role, keys, students));
        }
        if (phones.isEmpty()) return Set.of();
        Map<String, Set<String>> classes = new HashMap<>();
        for (Item i : items) if (!i.classId().isEmpty()) classes.computeIfAbsent(i.classId(), c -> {
            Set<String> in = new HashSet<>();
            db.list("SELECT id FROM student WHERE school_id = ? AND class_id = ?", news.schoolId(), c).forEach(r -> in.add((String) r.get("id")));
            return in;
        });
        Set<Message> out = new LinkedHashSet<>(); // two notices about the same thing make one sound
        for (Item i : items) for (Phone p : phones) {
            boolean forThem = p.portal().equals(i.portal()) && (i.audience().contains("*all") || i.audience().contains(p.role()))
                && (i.person().isEmpty() || p.keys().contains(i.person()))
                && (i.classId().isEmpty() || p.students().stream().anyMatch(classes.get(i.classId())::contains));
            if (forThem) out.add(new Message(p.address(), school, i.locked().isEmpty() ? TEXTS.getOrDefault(i.page(), "You have a new notification") : i.locked(), i.page()));
        }
        return out;
    }

    // ---------------------------------------------------------------- sending

    private void send(Set<Message> messages) throws IOException, InterruptedException {
        List<Message> all = List.copyOf(messages);
        for (int i = 0; i < all.size(); i += AT_ONCE) sendBatch(all.subList(i, Math.min(all.size(), i + AT_ONCE)));
    }

    private void sendBatch(List<Message> batch) throws IOException, InterruptedException {
        JsonNode answer = post("/send", batch.stream().map(m -> Map.of("to", m.to(), "title", m.title(), "body", m.body(), "data", Map.of("page", m.page()),
            "channelId", "default", "sound", "default", "priority", "high",
            "ttl", m.page().equals("transport") ? 3600 : 3 * 24 * 3600)) // old news about the bus only confuses
            .toList()).path("data");
        for (int i = 0; i < batch.size() && i < answer.size(); i++) {
            JsonNode t = answer.get(i);
            if (t.path("status").asString("").equals("ok")) tickets.add(new Ticket(t.path("id").asString(""), batch.get(i).to(), db.now()));
            else failed(t, batch.get(i).to());
        }
    }

    /** Expo knows some minutes later whether Google or Apple took the message, and which phones no longer have the app. */
    @Scheduled(initialDelay = 5, fixedDelay = 5, timeUnit = TimeUnit.MINUTES)
    void checkReceipts() { checkReceipts(db.now().minusMinutes(15)); }

    public void checkReceipts(LocalDateTime sentBefore) {
        while (true) {
            Map<String, String> ask = new HashMap<>();
            for (Ticket t; ask.size() < RECEIPTS_AT_ONCE && (t = tickets.peek()) != null && !t.sentAt().isAfter(sentBefore); tickets.poll()) ask.put(t.id(), t.address());
            if (ask.isEmpty()) return;
            try {
                JsonNode found = post("/getReceipts", Map.of("ids", ask.keySet())).path("data");
                for (var r : found.properties()) if (!r.getValue().path("status").asString("").equals("ok") && ask.containsKey(r.getKey())) failed(r.getValue(), ask.get(r.getKey()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                LOG.warn("Could not ask what became of the phone notifications: {}", e.toString());
                return;
            }
        }
    }

    private void failed(JsonNode answer, String address) {
        String why = answer.path("details").path("error").asString("");
        if (why.equals("DeviceNotRegistered")) db.update("UPDATE auth_token SET phone_address = NULL WHERE phone_address = ?", address); // the app was removed
        else LOG.warn("A phone notification was refused: {} {}", why, answer.path("message").asString("").replace(address, "(phone)"));
    }

    private JsonNode post(String path, Object body) throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json").header("Accept", "application/json");
        if (!accessToken.isEmpty()) req.header("Authorization", "Bearer " + accessToken);
        req.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        for (int i = 1; ; i++) {
            var res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) return json.readTree(res.body());
            boolean later = res.statusCode() == 429 || res.statusCode() >= 500;
            if (!later || i == TRIES) throw new IOException("the service answered " + res.statusCode());
            Thread.sleep(2000L * i);
        }
    }
}
