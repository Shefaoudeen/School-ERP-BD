package com.schoolerp.backend;

import com.jayway.jsonpath.JsonPath;
import com.schoolerp.backend.common.Db;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Calls the API as a real client does. Every test class works in schools of its own. */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class ApiTest {
    static final String PASSWORD = "new-password-1";
    private static final Object PLATFORM = new Object();

    @Autowired MockMvc mvc;
    @Autowired Db db;

    /** Sends JSON written with single quotes, checks the status and returns the body. */
    String call(String token, String method, String path, int status, String json, Object... args) {
        try {
            var req = request(HttpMethod.valueOf(method), "/api/v1" + path);
            if (token != null) req.header("Authorization", "Bearer " + token);
            if (json != null) req.contentType(MediaType.APPLICATION_JSON).content(json.formatted(args).replace('\'', '"'));
            var res = mvc.perform(req).andReturn().getResponse();
            assertEquals(status, res.getStatus(), method + " " + path + " -> " + res.getContentAsString());
            return res.getContentAsString();
        } catch (Exception e) {
            throw new IllegalStateException(method + " " + path, e);
        }
    }

    String get(String token, String path) { return call(token, "GET", path, 200, null); }
    long add(String token, String path, String json, Object... args) { return id(call(token, "POST", path, 201, json, args)); }

    static <T> T read(String json, String path) { return JsonPath.read(json, path); }
    static long id(String json) { return ((Number) read(json, "$.id")).longValue(); }
    static double num(String json, String path) { return ((Number) read(json, path)).doubleValue(); }

    static String unique(String prefix) { return prefix + UUID.randomUUID().toString().substring(0, 8); }

    String login(String username, String password) {
        return read(call(null, "POST", "/auth/login", 200, "{'username':'%s','password':'%s'}", username, password), "$.token");
    }

    /** Signs in with a one-time password and replaces it. */
    String firstLogin(String username, String temporary) {
        String token = login(username, temporary);
        call(token, "POST", "/auth/change-password", 200, "{'currentPassword':'%s','newPassword':'%s'}", temporary, PASSWORD);
        return token;
    }

    String platform() {
        synchronized (PLATFORM) {
            boolean first = db.count("SELECT COUNT(*) FROM user_account WHERE username = 'platform' AND must_change_password = TRUE") > 0;
            return first ? firstLogin("platform", "first-password") : login("platform", PASSWORD);
        }
    }
}
