package com.schoolerp.backend.security;

import com.schoolerp.backend.common.Db;
import com.schoolerp.backend.error.ApiException;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class AuthService {
    private static final int MAX_FAILED = 5;
    private static final int LOCK_MINUTES = 15;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Db db;
    private final PasswordEncoder encoder;
    private final int tokenHours, phoneTokenDays;
    private final String dummyHash;
    private final boolean listUsernames;

    public AuthService(Db db, PasswordEncoder encoder, @Value("${schoolerp.token-hours:8}") int tokenHours,
                       @Value("${schoolerp.phone-token-days:30}") int phoneTokenDays,
                       @Value("${schoolerp.list-usernames:false}") boolean listUsernames) {
        this.listUsernames = listUsernames;
        if (listUsernames) LoggerFactory.getLogger(AuthService.class).warn("LIST_USERNAMES is on: the sign-in screen shows every username. Turn it off in production.");
        this.db = db;
        this.encoder = encoder;
        this.tokenHours = tokenHours;
        this.phoneTokenDays = phoneTokenDays;
        this.dummyHash = encoder.encode(randomText(16));
    }

    /** For the username menu on the sign-in screen while testing. Empty unless LIST_USERNAMES is on, so nobody can look up who has a login. */
    public List<Map<String, Object>> usernames() {
        return listUsernames ? db.list("SELECT u.portal, u.position, u.username FROM user_account u LEFT JOIN school s ON s.id = u.school_id "
            + "WHERE u.active = TRUE AND (u.school_id IS NULL OR s.active = TRUE) ORDER BY u.id") : List.of();
    }

    /** phone: the sign-in comes from the mobile app, which keeps the token in the protected storage of the phone, so it lasts longer.
     *  A failed attempt must stay counted, so ApiException does not roll back. */
    @Transactional(noRollbackFor = ApiException.class)
    public Map<String, Object> login(String username, String password, boolean phone) {
        var row = db.one("SELECT * FROM user_account WHERE username = ? FOR UPDATE", username.trim().toLowerCase()).orElse(null);
        // Hash even for unknown users, so the response time does not reveal which usernames exist.
        boolean matches = encoder.matches(password, row == null ? dummyHash : (String) row.get("passwordHash"));
        if (row == null) throw badLogin();
        LocalDateTime now = db.now();
        LocalDateTime lockedUntil = (LocalDateTime) row.get("lockedUntil");
        if (lockedUntil != null && lockedUntil.isAfter(now)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOCKED", "Too many failed attempts. Try again in " + LOCK_MINUTES + " minutes");
        }
        if (!matches) {
            int failed = ((Number) row.get("failedLogins")).intValue() + 1;
            boolean lock = failed >= MAX_FAILED;
            db.update("UPDATE user_account SET failed_logins = ?, locked_until = ? WHERE id = ?",
                lock ? 0 : failed, lock ? now.plusMinutes(LOCK_MINUTES) : null, row.get("id"));
            throw badLogin();
        }
        // The password is right, so it is safe to say why the door stays closed.
        if (row.get("schoolId") != null && db.count("SELECT COUNT(*) FROM school WHERE id = ? AND active = TRUE", row.get("schoolId")) == 0) {
            throw new ApiException(HttpStatus.FORBIDDEN, "SCHOOL_CLOSED", "Sign-in for this school is switched off");
        }
        if (!Boolean.TRUE.equals(row.get("active"))) throw new ApiException(HttpStatus.FORBIDDEN, "SUSPENDED", "This login is suspended. Please contact the school office");

        db.update("UPDATE user_account SET failed_logins = 0, locked_until = NULL, last_seen_at = ? WHERE id = ?", now, row.get("id"));
        db.update("DELETE FROM auth_token WHERE user_id = ? AND expires_at < ?", row.get("id"), now);
        String token = randomText(32);
        LocalDateTime until = phone ? now.plusDays(phoneTokenDays) : now.plusHours(tokenHours);
        db.update("INSERT INTO auth_token (token_hash, user_id, created_at, expires_at) VALUES (?, ?, ?, ?)",
            sha256(token), row.get("id"), now, until);
        return Map.of("token", token, "expiresAt", until, "user", resolve(token).orElseThrow());
    }

    public Optional<AuthUser> resolve(String token) {
        return db.one("SELECT u.*, s.name AS school_name FROM auth_token t JOIN user_account u ON u.id = t.user_id LEFT JOIN school s ON s.id = u.school_id "
                + "WHERE t.token_hash = ? AND t.expires_at > ? AND u.active = TRUE AND (u.school_id IS NULL OR s.active = TRUE)",
                sha256(token), db.now())
            .map(r -> new AuthUser(Db.id(r, "id"), Db.id(r, "schoolId"), (String) r.get("schoolName"), (String) r.get("username"), (String) r.get("portal"),
                (String) r.get("position"), (String) r.get("displayName"), (String) r.get("title"), (String) r.get("staffId"), (String) r.get("studentId"),
                Boolean.TRUE.equals(r.get("mustChangePassword"))));
    }

    public void logout(String token) { db.update("DELETE FROM auth_token WHERE token_hash = ?", sha256(token)); }

    /** Where notifications for this sign-in go. null switches them off. A phone belongs to the person who signed in on it last. */
    @Transactional
    public void phone(String token, String address) {
        if (address != null) db.update("UPDATE auth_token SET phone_address = NULL WHERE phone_address = ?", address);
        db.update("UPDATE auth_token SET phone_address = ? WHERE token_hash = ?", address, sha256(token));
    }

    List<String> children(AuthUser user) {
        return db.list("SELECT student_id AS id FROM account_child WHERE account_id = ? ORDER BY student_id", user.id()).stream().map(r -> (String) r.get("id")).toList();
    }

    /** The id of the school's logo. Another id tells a device that the one it keeps is old. */
    String logo(AuthUser user) {
        return user.schoolId() == null ? "" : db.one("SELECT logo_file FROM school WHERE id = ?", user.schoolId()).map(r -> (String) r.get("logoFile")).orElse("");
    }

    /** Signs out every other session of this user. */
    @Transactional
    public void changePassword(AuthUser user, String token, String current, String next) {
        var row = db.one("SELECT password_hash FROM user_account WHERE id = ? FOR UPDATE", user.id()).orElseThrow();
        String hash = (String) row.get("passwordHash");
        if (!encoder.matches(current, hash)) throw ApiException.bad("Current password is wrong");
        if (encoder.matches(next, hash)) throw ApiException.bad("Choose a password you are not already using");
        db.update("UPDATE user_account SET password_hash = ?, must_change_password = FALSE WHERE id = ?", encoder.encode(next), user.id());
        db.update("DELETE FROM auth_token WHERE user_id = ? AND token_hash <> ?", user.id(), sha256(token));
    }

    private static ApiException badLogin() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Wrong username or password");
    }

    public static String randomText(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
