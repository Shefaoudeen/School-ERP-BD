package com.schoolerp.backend.files;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.error.ApiException;
import com.schoolerp.backend.records.Attached;
import com.schoolerp.backend.security.AuthService;
import com.schoolerp.backend.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Takes in files and gives them only to people who may see the record they belong to. */
@Service
public class FileService {
    private static final Logger LOG = LoggerFactory.getLogger(FileService.class);
    private static final int LINK_MINUTES = 5, LOGO_KB = 500, A_DAY_PER_PERSON = 100, KEEP_UNUSED_DAYS = 7;

    /** The only kinds of files that are taken, and how a browser is told to treat them. Never pages or scripts. */
    private static final Map<String, String> TYPES = Map.ofEntries(
        Map.entry("pdf", "application/pdf"), Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"), Map.entry("png", "image/png"),
        Map.entry("doc", "application/msword"), Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        Map.entry("ppt", "application/vnd.ms-powerpoint"), Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"), Map.entry("sb3", "application/octet-stream"));

    record Opened(String name, String type, long size, InputStream content) { }

    private final Db db;
    private final Attached attached;
    private final FileStore store;

    FileService(Db db, Attached attached, @Value("${schoolerp.files.endpoint:}") String endpoint, @Value("${schoolerp.files.bucket:}") String bucket,
                @Value("${schoolerp.files.access-key:}") String accessKey, @Value("${schoolerp.files.secret-key:}") String secretKey, @Value("${schoolerp.files.folder:files}") String folder) {
        this.db = db;
        this.attached = attached;
        if (endpoint.isBlank()) {
            store = new FolderStore(Path.of(folder));
            LOG.info("Uploaded files are kept in the folder {} of this computer. For real use set R2_ENDPOINT and the other R2_ values", Path.of(folder).toAbsolutePath().normalize());
        } else {
            if (bucket.isBlank() || accessKey.isBlank() || secretKey.isBlank()) throw new IllegalStateException("R2_ENDPOINT is set, but R2_BUCKET, R2_ACCESS_KEY or R2_SECRET_KEY is empty");
            store = new R2Store(endpoint.strip(), bucket.strip(), accessKey.strip(), secretKey.strip(), "auto");
            LOG.info("Uploaded files are kept in the bucket {}", bucket.strip());
        }
    }

    /** folder: what the file is for, such as "homework". The bucket has school-1/homework/2026-12/, and photos without a month because they stay. */
    Map<String, Object> save(AuthUser user, String folder, MultipartFile file, String given) {
        String name = cleanName(given), ending = ending(name);
        attached.checkUpload(user, folder, ending, file.getSize());
        String id = store(user, user.schoolId(), folder, name, file);
        return Db.row("id", id, "name", name, "size", file.getSize());
    }

    private String store(AuthUser user, long school, String folder, String name, MultipartFile file) {
        String ending = ending(name), type = TYPES.get(ending);
        if (file.isEmpty()) throw ApiException.bad("The file is empty");
        if (db.count("SELECT COUNT(*) FROM stored_file WHERE uploaded_by = ? AND created_at > ?", user.id(), db.now().minusDays(1)) >= A_DAY_PER_PERSON)
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY", "You have sent many files today. Please try again tomorrow");
        String id = UUID.randomUUID().toString(), month = folder.equals("photos") || folder.equals("logo") ? "" : db.today().toString().substring(0, 7) + "/", place = "school-" + school + "/" + folder + "/" + month + id + "." + ending;
        Path copy = null;
        try {
            copy = Files.createTempFile("upload-", null);
            try (InputStream in = file.getInputStream()) { Files.copy(in, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
            if (!looksLike(ending, copy)) throw ApiException.bad("This file is damaged, or it is not a real " + ending.toUpperCase() + " file");
            store.put(place, copy, type);
        } catch (IOException e) {
            LOG.error("A file could not be stored: {}", e.toString());
            throw unavailable();
        } finally {
            try { if (copy != null) Files.deleteIfExists(copy); } catch (IOException ignored) { } // the system empties this folder
        }
        db.update("INSERT INTO stored_file (id, school_id, uploaded_by, folder, name, size_bytes, place, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", id, school, user.id(), folder, name, file.getSize(), place, db.now());
        return id;
    }

    /** The platform owner gives a school its logo. The one before is removed later, with the other unused files. */
    @Transactional
    public void saveLogo(AuthUser user, long school, MultipartFile file) {
        String name = cleanName(file.getOriginalFilename());
        if (!Set.of("png", "jpg", "jpeg").contains(ending(name))) throw ApiException.bad("A logo must be a PNG or JPG picture");
        if (file.getSize() > LOGO_KB * 1024L) throw ApiException.bad("The logo is larger than " + LOGO_KB + " KB");
        if (db.count("SELECT COUNT(*) FROM school WHERE id = ?", school) == 0) throw ApiException.notFound("School");
        setLogo(user, school, store(user, school, "logo", name, file));
    }

    @Transactional
    public void removeLogo(AuthUser user, long school) { setLogo(user, school, ""); }

    private void setLogo(AuthUser user, long school, String id) {
        if (db.update("UPDATE school SET logo_file = ? WHERE id = ?", id, school) == 0) throw ApiException.notFound("School");
        db.audit(user, id.isEmpty() ? "remove logo" : "set logo", "school", school, null);
    }

    /** The logo itself, written so that a page can show it and a phone can keep it. Empty when the school has none. */
    String logo(long school) {
        var f = db.one("SELECT f.name, f.place FROM school s JOIN stored_file f ON f.id = s.logo_file WHERE s.id = ?", school).orElse(null);
        if (f == null) return "";
        try (InputStream in = store.get((String) f.get("place"))) {
            return "data:" + TYPES.get(ending((String) f.get("name"))) + ";base64," + Base64.getEncoder().encodeToString(in.readAllBytes());
        } catch (IOException e) {
            LOG.error("A logo could not be read: {}", e.toString());
            throw unavailable();
        }
    }

    /** A link for this person that works for a few minutes, so a browser can open the file without a sign-in. */
    String link(AuthUser user, String id) {
        boolean own = db.count("SELECT COUNT(*) FROM stored_file WHERE id = ? AND school_id = ? AND uploaded_by = ? AND kept_in = ''", id, user.schoolId(), user.id()) > 0;
        if (!own && (db.count("SELECT COUNT(*) FROM stored_file WHERE id = ? AND school_id = ?", id, user.schoolId()) == 0 || !attached.mayOpen(user, id))) throw ApiException.notFound("File");
        String token = AuthService.randomText(32);
        db.update("DELETE FROM file_link WHERE expires_at < ?", db.now());
        db.update("INSERT INTO file_link (token_hash, file_id, expires_at) VALUES (?, ?, ?)", AuthService.sha256(token), id, db.now().plusMinutes(LINK_MINUTES));
        return "/api/v1/files/open/" + token;
    }

    Opened open(String token) {
        var f = db.one("SELECT f.name, f.place, f.size_bytes FROM file_link l JOIN stored_file f ON f.id = l.file_id WHERE l.token_hash = ? AND l.expires_at > ?", AuthService.sha256(token), db.now())
            .orElseThrow(() -> new ApiException(HttpStatus.GONE, "LINK_ENDED", "This link has ended. Please open the file again from the page"));
        String name = (String) f.get("name");
        try {
            return new Opened(name, TYPES.getOrDefault(ending(name), "application/octet-stream"), ((Number) f.get("sizeBytes")).longValue(), store.get((String) f.get("place")));
        } catch (IOException e) {
            LOG.error("A file could not be read: {}", e.toString());
            throw unavailable();
        }
    }

    /** Tells in the log at every start whether the bucket and its keys work, so a wrong key is not found by a parent. */
    @EventListener(ApplicationReadyEvent.class)
    void tryBucket() {
        if (store instanceof R2Store) Thread.startVirtualThread(() -> {
            try {
                Path test = Files.createTempFile("bucket-", null);
                try {
                    store.put("connection-test.txt", test, "text/plain");
                    store.get("connection-test.txt").close();
                    store.delete("connection-test.txt");
                } finally { Files.deleteIfExists(test); }
                LOG.info("The bucket works: files can be saved, read and removed");
            } catch (IOException | RuntimeException e) {
                LOG.error("The bucket does not work. Check the four R2_ values in .env. {}", e.toString());
            }
        });
    }

    /** Files that no record uses any more: replaced, removed, or sent with a form that was not saved. */
    @Scheduled(initialDelay = 15, fixedDelay = 6 * 60, timeUnit = TimeUnit.MINUTES)
    public void removeUnused() {
        for (var f : attached.unused(db.now().minusDays(KEEP_UNUSED_DAYS))) {
            try {
                store.delete((String) f.get("place"));
                db.update("DELETE FROM stored_file WHERE id = ?", f.get("id"));
            } catch (IOException e) {
                LOG.warn("An unused file could not be removed: {}", e.toString());
                return; // tried again later
            }
        }
    }

    private static ApiException unavailable() { return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "FILES_DOWN", "Files are not available right now. Please try again in a few minutes"); }

    private static String ending(String name) { return name.substring(name.lastIndexOf('.') + 1).toLowerCase(); }

    private static String cleanName(String given) {
        String n = given == null ? "" : given.substring(Math.max(given.lastIndexOf('/'), given.lastIndexOf('\\')) + 1).replaceAll("[\\p{Cntrl}<>:\"|?*]", "_").strip();
        int dot = n.lastIndexOf('.');
        return n.length() <= 150 || dot < 0 ? n.substring(0, Math.min(n.length(), 150)) : n.substring(0, 140) + n.substring(dot).substring(0, Math.min(10, n.length() - dot));
    }

    /** The first bytes tell what a file really is. */
    private static boolean looksLike(String ending, Path file) throws IOException {
        byte[] b;
        try (InputStream in = Files.newInputStream(file)) { b = in.readNBytes(1024); }
        return switch (ending) {
            case "pdf" -> new String(b, java.nio.charset.StandardCharsets.ISO_8859_1).contains("%PDF-");
            case "jpg", "jpeg" -> starts(b, 0xFF, 0xD8, 0xFF);
            case "png" -> starts(b, 0x89, 'P', 'N', 'G');
            case "docx", "pptx", "xlsx", "sb3" -> starts(b, 'P', 'K');
            default -> starts(b, 0xD0, 0xCF, 0x11, 0xE0); // doc, ppt
        };
    }
    private static boolean starts(byte[] b, int... with) {
        if (b.length < with.length) return false;
        for (int i = 0; i < with.length; i++) if ((b[i] & 0xFF) != with[i]) return false;
        return true;
    }
}
