package com.schoolerp.backend;

import com.schoolerp.backend.files.FileService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Who may send and open which file. A small server stands in for the bucket. */
class FileTests extends ApiTest {
    private static final Map<String, byte[]> BUCKET = new ConcurrentHashMap<>();
    private static final HttpServer R2 = r2();
    private static final byte[] PDF = "%PDF-1.7 homework".getBytes(StandardCharsets.UTF_8), JPG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3};

    private static HttpServer r2() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            s.createContext("/", x -> {
                byte[] sent = x.getRequestBody().readAllBytes(), answer = {};
                String path = x.getRequestURI().getPath(), key = x.getRequestHeaders().getFirst("Authorization");
                int status = 200;
                if (key == null || !key.startsWith("AWS4-HMAC-SHA256 Credential=key/") || !path.startsWith("/test-bucket/") || !hash(sent).equals(x.getRequestHeaders().getFirst("x-amz-content-sha256"))) status = 403;
                else switch (x.getRequestMethod()) {
                    case "PUT" -> BUCKET.put(path.substring(13), sent);
                    case "DELETE" -> { BUCKET.remove(path.substring(13)); status = 204; }
                    default -> { answer = BUCKET.get(path.substring(13)); if (answer == null) { status = 404; answer = new byte[0]; } }
                }
                x.sendResponseHeaders(status, answer.length == 0 ? -1 : answer.length);
                x.getResponseBody().write(answer);
                x.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hash(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void bucket(DynamicPropertyRegistry r) {
        r.add("schoolerp.files.endpoint", () -> "http://localhost:" + R2.getAddress().getPort());
        r.add("schoolerp.files.bucket", () -> "test-bucket");
        r.add("schoolerp.files.access-key", () -> "key");
        r.add("schoolerp.files.secret-key", () -> "secret");
    }

    @AfterAll
    static void close() { R2.stop(0); }

    @Autowired FileService files;
    private long school;
    private String it, office, hr, teacher, otherTeacher, parent, otherParent, classmateParent, guardian, student, employee, accountant, admissions, principal;

    @BeforeAll
    void school() {
        it = newSchool();
        school = db.count("SELECT MAX(id) FROM school");
        office = person("administration", "administrator", "'name':'Office'");
        hr = person("hr", "manager", "'name':'Hema'");
        save(hr, "{'kind':'staff','id':'T1','set':{'name':'Kavitha','department':'Teaching','status':'Active','docs':{'Identity proof':'Missing'}}}", "{'kind':'staff','id':'T2','set':{'name':'Latha','department':'Teaching','status':'Active'}}");
        save(office, "{'kind':'school_class','id':'7B','set':{'teacher_id':'T1'}}", "{'kind':'school_class','id':'5A','set':{'teacher_id':'T2'}}");
        for (String[] s : new String[][]{{"7B-1", "7B", "Ananya"}, {"7B-2", "7B", "Bala"}, {"5A-1", "5A", "Charu"}})
            save(office, "{'kind':'student','id':'" + s[0] + "','set':{'name':'" + s[2] + "','class_id':'" + s[1] + "','admission_no':'N" + s[0] + "','status':'Active','docs':{'Birth certificate':'Missing','Medical form':'Verified'}}}");
        teacher = person("teacher", "classteacher", "'staffId':'T1'");
        otherTeacher = person("teacher", "classteacher", "'staffId':'T2'");
        employee = person("employee", "teaching", "'staffId':'T1'");
        student = person("student", "student", "'studentId':'7B-1'");
        parent = person("parent", "parent", "'name':'Suresh','children':['7B-1']");
        guardian = person("parent", "guardian", "'name':'Mani','children':['7B-1']");
        classmateParent = person("parent", "parent", "'name':'Bose','children':['7B-2']");
        otherParent = person("parent", "parent", "'name':'Devi','children':['5A-1']");
        accountant = person("finance", "accountant", "'name':'Arun'");
        admissions = person("admissions", "admissionhead", "'name':'Asha'");
        principal = person("principal", "principal", "'name':'Priya'");
    }

    private String newSchool() {
        String made = call(platform(), "POST", "/schools", 201, "{'code':'%s','name':'File School','username':'%s','adminName':'Ravi'}", unique("S"), unique("it."));
        return firstLogin(read(made, "$.username"), read(made, "$.temporaryPassword"));
    }
    private String person(String portal, String position, String more) {
        String made = call(it, "POST", "/logins", 201, "{'portal':'%s','position':'%s','username':'%s',%s}", portal, position, unique("p."), more);
        return firstLogin(read(made, "$.username"), read(made, "$.temporaryPassword"));
    }
    private String save(String token, String... changes) { return call(token, "POST", "/records", 200, "{'changes':[" + String.join(",", changes) + "]}"); }
    private void refused(String token, int status, String change) { call(token, "POST", "/records", status, "{'changes':[" + change + "]}"); }

    private String send(String token, String folder, String name, byte[] content, int status) {
        try {
            var res = mvc.perform(multipart("/api/v1/files").file(new MockMultipartFile("file", name, null, content)).param("folder", folder).header("Authorization", "Bearer " + token)).andReturn().getResponse();
            assertEquals(status, res.getStatus(), res.getContentAsString());
            return status == 200 ? read(res.getContentAsString(), "$.id") : res.getContentAsString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
    private String send(String token, String folder, String name, byte[] content) { return send(token, folder, name, content, 200); }

    private byte[] open(String url, int status) {
        try {
            var res = mvc.perform(request("GET", java.net.URI.create(url))).andReturn();
            if (res.getRequest().isAsyncStarted()) res.getAsyncResult();
            assertEquals(status, res.getResponse().getStatus());
            return res.getResponse().getContentAsByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
    private void opens(String token, String id, byte[] content) { assertArrayEquals(content, open(read(call(token, "POST", "/files/" + id + "/link", 200, null), "$.url"), 200)); }
    private void cannotOpen(String id, String... tokens) { for (String t : tokens) call(t, "POST", "/files/" + id + "/link", 404, null); }
    private String place(String id) { return (String) db.one("SELECT place FROM stored_file WHERE id = ?", id).orElseThrow().get("place"); }
    private long version(String kind, String id) { return db.count("SELECT version FROM " + kind + " WHERE id = ? AND school_id = ?", id, school); }
    private String cardPhoto() { return (String) db.one("SELECT photo_file AS f FROM student WHERE id = '5A-1' AND school_id = ?", school).orElseThrow().get("f"); }

    private String homework() {
        String id = unique("H");
        save(teacher, "{'kind':'homework','id':'" + id + "','set':{'staff_id':'T1','class_id':'7B','title':'Fractions','set_on':'" + db.today() + "','due_on':'" + db.today().plusDays(2) + "','file':'sheet.pdf','file_id':'" + send(teacher, "homework", "sheet.pdf", PDF) + "'}}");
        return id;
    }
    private String handIn(String homework, String file) {
        return "{'kind':'submission','id':'" + homework + "|7B-1','set':{'homework_id':'" + homework + "','student_id':'7B-1','status':'Submitted','file':'a.pdf','file_id':'" + file + "'}}";
    }

    @Test
    void aStudentSendsHomeworkAndTheTeacherOpensIt() {
        String h = homework(), sheet = (String) db.one("SELECT file_id AS f FROM homework WHERE id = ?", h).orElseThrow().get("f"), work = send(student, "homework", "../my work.pdf", PDF);
        cannotOpen(work, teacher, parent); // nobody sees it before it is handed in
        save(student, handIn(h, work));
        for (String t : new String[]{student, parent, teacher}) opens(t, work, PDF);
        cannotOpen(work, otherTeacher, otherParent, classmateParent, accountant, principal);
        for (String t : new String[]{student, classmateParent}) opens(t, sheet, PDF);
        cannotOpen(sheet, otherParent);
        assertTrue(place(work).matches("school-\\d+/homework/\\d{4}-\\d\\d/" + work + "\\.pdf"), place(work));
        assertArrayEquals(PDF, BUCKET.get(place(work)));
    }

    @Test
    void aFileOfSomeoneElseCannotBeTaken() {
        String h = homework(), work = send(student, "homework", "work.pdf", PDF);
        refused(parent, 422, handIn(h, work)); // sent by the student, not by this parent
        save(student, handIn(h, work));
        String theirs = "{'kind':'submission','id':'" + h + "|7B-2','set':{'homework_id':'" + h + "','student_id':'7B-2','status':'Submitted','file_id':'" + work + "'}}";
        refused(classmateParent, 422, theirs);
        cannotOpen(work, classmateParent);
        String other = newSchool();
        call(other, "POST", "/files/" + work + "/link", 404, null);
        call(null, "POST", "/files/" + work + "/link", 401, null);
    }

    @Test
    void onlyRealFilesInTheirOwnFolderAreTaken() {
        send(student, "homework", "page.html", "<script>".getBytes(StandardCharsets.UTF_8), 422);
        send(student, "homework", "virus.pdf", "MZ program".getBytes(StandardCharsets.UTF_8), 422);
        send(student, "homework", "empty.pdf", new byte[0], 422);
        send(student, "bills", "bill.pdf", PDF, 403);
        send(student, "../other", "a.pdf", PDF, 422);
        send(office, "photos", "photo.pdf", PDF, 422);
        send(guardian, "student-docs", "a.pdf", PDF, 403);
        byte[] big = Arrays.copyOf(PDF, 5 * 1024 * 1024 + 1);
        assertTrue(send(accountant, "bills", "bill.pdf", big, 422).contains("5 MB"));
        send(student, "homework", "large.pdf", big);
    }

    @Test
    void documentsAreForTheFamilyAndTheOffice() {
        String paper = send(parent, "student-docs", "birth.jpg", JPG);
        save(parent, "{'kind':'student','id':'7B-1','version':" + version("student", "7B-1") + ",'set':{'docs':{'Birth certificate':'Uploaded','Medical form':'Verified'},'doc_files':{'Birth certificate':'" + paper + "'}}}");
        opens(parent, paper, JPG);
        opens(office, paper, JPG);
        cannotOpen(paper, teacher, student, guardian, classmateParent, principal, accountant, hr);
        // A document that the office has accepted keeps its file
        String swap = send(parent, "student-docs", "other.jpg", JPG);
        refused(parent, 403, "{'kind':'student','id':'7B-1','version':" + version("student", "7B-1") + ",'set':{'doc_files':{'Birth certificate':'" + paper + "','Medical form':'" + swap + "'}}}");
    }

    @Test
    void aPhotoGoesOnTheCardWhenTheOfficeAcceptsIt() {
        String sent = send(otherParent, "photos", "me.jpg", JPG);
        assertTrue(place(sent).matches("school-\\d+/photos/" + sent + "\\.jpg"), place(sent));
        save(otherParent, "{'kind':'student','id':'5A-1','version':" + version("student", "5A-1") + ",'set':{'docs':{'Birth certificate':'Missing','Medical form':'Verified','Photograph':'Uploaded'},'doc_files':{'Photograph':'" + sent + "'}}}");
        refused(otherParent, 403, "{'kind':'student','id':'5A-1','version':" + version("student", "5A-1") + ",'set':{'photo_file':'" + sent + "'}}");
        assertEquals("", cardPhoto());
        cannotOpen(sent, otherTeacher);
        save(office, "{'kind':'student','id':'5A-1','version':" + version("student", "5A-1") + ",'set':{'photo':true,'docs':{'Birth certificate':'Missing','Medical form':'Verified'}}}"); // what the page sends for "Verify"
        assertEquals(sent, cardPhoto());
        for (String t : new String[]{otherTeacher, office, otherParent}) opens(t, sent, JPG);
        cannotOpen(sent, classmateParent, teacher);
        // The office replaces it, and takes it away
        String better = send(office, "photos", "better.png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 1});
        save(office, "{'kind':'student','id':'5A-1','version':" + version("student", "5A-1") + ",'set':{'photo_file':'" + better + "'}}");
        assertEquals(better, cardPhoto());
        save(office, "{'kind':'student','id':'5A-1','version':" + version("student", "5A-1") + ",'set':{'photo':false}}");
        assertEquals("", cardPhoto());
    }

    @Test
    void admissionPapersFollowTheChildIntoTheStudentList() {
        String a = unique("AP"), number = unique("ADM"), paper = send(admissions, "admission-docs", "birth.pdf", PDF);
        save(admissions, "{'kind':'application','id':'" + a + "','set':{'child':'Dev','status':'Offered','docs':{'Birth certificate':'Verified'},'doc_files':{'Birth certificate':'" + paper + "'}}}");
        opens(admissions, paper, PDF);
        opens(principal, paper, PDF);
        cannotOpen(paper, office, teacher, parent);
        String answer = save(admissions, "{'kind':'application','id':'" + a + "','version':1,'set':{'status':'Enrolled','admission_no':'" + number + "'}}",
            "{'kind':'student','id':'" + number + "','set':{'name':'Dev','admission_no':'" + number + "','status':'Joining','docs':{'Birth certificate':'Verified'}}}");
        assertTrue(answer.contains("\"student\"") && answer.contains(paper), answer);
        opens(office, paper, PDF);
        save(office, "{'kind':'student','id':'" + number + "','version':1,'set':{'phone':'9000000000'}}");
        opens(office, paper, PDF);
    }

    @Test
    void staffDocumentsAndBills() {
        String proof = send(employee, "staff-docs", "id.jpg", JPG);
        save(employee, "{'kind':'staff','id':'T1','version':" + version("staff", "T1") + ",'set':{'docs':{'Identity proof':'To check'},'doc_files':{'Identity proof':'" + proof + "'}}}");
        opens(hr, proof, JPG);
        cannotOpen(proof, office, principal, otherTeacher, parent);
        String bill = send(accountant, "bills", "bill.pdf", PDF);
        save(accountant, "{'kind':'expense','id':'" + unique("E") + "','set':{'day':'" + db.today() + "','amount':100,'status':'Waiting','bill_file':'bill.pdf','file_id':'" + bill + "'}}");
        opens(person("finance", "admin", "'name':'Fina'"), bill, PDF);
        cannotOpen(bill, office, teacher, parent);
    }

    private String logo(String token, long of, String name, byte[] content, int status) {
        try {
            var res = mvc.perform(multipart("/api/v1/files/logo/" + of).file(new MockMultipartFile("file", name, null, content)).header("Authorization", "Bearer " + token)).andReturn().getResponse();
            assertEquals(status, res.getStatus(), res.getContentAsString());
            return res.getContentAsString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
    private String shownTo(String token) { return read(call(token, "GET", "/files/logo", 200, null), "$.picture"); }

    @Test
    void eachSchoolSeesItsOwnLogo() {
        String platform = platform(), other = newSchool(), none = newSchool();
        long second = db.count("SELECT MAX(id) FROM school") - 1;
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 7};
        logo(platform, school, "crest.jpg", JPG, 200);
        logo(platform, second, "crest.png", png, 200);
        assertEquals("data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(JPG), shownTo(parent));
        assertEquals("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png), shownTo(other));
        assertEquals("", shownTo(none));
        assertEquals("", read(call(none, "GET", "/auth/me", 200, null), "$.logo"));
        String first = read(call(parent, "GET", "/auth/me", 200, null), "$.logo");
        assertTrue(place(first).matches("school-" + school + "/logo/" + first + "\\.jpg"), place(first));
        cannotOpen(first, other);

        // Only the platform owner changes it, and only real, small pictures are taken
        logo(it, school, "mine.png", png, 403);
        call(parent, "GET", "/files/logo/" + second, 403, null);
        call(null, "GET", "/files/logo", 401, null);
        logo(platform, school, "logo.pdf", PDF, 422);
        logo(platform, school, "logo.png", PDF, 422);
        logo(platform, school, "logo.jpg", Arrays.copyOf(JPG, 500 * 1024 + 1), 422);
        logo(platform, 999999, "logo.jpg", JPG, 404);

        // A logo in use stays however old it is. The one before it is cleaned away
        logo(platform, school, "new.png", png, 200);
        String now = read(call(parent, "GET", "/auth/me", 200, null), "$.logo"), old = place(first);
        db.update("UPDATE stored_file SET created_at = ? WHERE id IN (?, ?)", db.now().minusDays(8), first, now);
        files.removeUnused();
        assertFalse(BUCKET.containsKey(old));
        assertTrue(shownTo(parent).startsWith("data:image/png"));
        call(platform, "DELETE", "/files/logo/" + school, 200, null);
        assertEquals("", shownTo(parent));
    }

    @Test
    void aLinkEndsAndUnusedFilesAreRemoved() {
        String h = homework(), kept = send(student, "homework", "kept.pdf", PDF), unused = send(student, "homework", "unused.pdf", PDF), fresh = send(student, "homework", "fresh.pdf", PDF);
        save(student, handIn(h, kept));
        String url = read(call(student, "POST", "/files/" + kept + "/link", 200, null), "$.url");
        open(url, 200);
        db.update("UPDATE file_link SET expires_at = ? WHERE file_id = ?", db.now().minusMinutes(1), kept);
        open(url, 410);
        String gone = place(unused);
        db.update("UPDATE stored_file SET created_at = ? WHERE id IN (?, ?)", db.now().minusDays(8), kept, unused);
        files.removeUnused();
        assertFalse(BUCKET.containsKey(gone));
        cannotOpen(unused, student);
        opens(student, kept, PDF);
        opens(student, fresh, PDF);
    }
}
