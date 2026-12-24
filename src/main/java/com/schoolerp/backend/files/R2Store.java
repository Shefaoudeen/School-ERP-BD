package com.schoolerp.backend.files;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** A private bucket of Cloudflare R2. It speaks the S3 protocol, so any other S3 storage works too. */
class R2Store implements FileStore {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final String NOTHING = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"; // SHA-256 of no content

    private final String endpoint, bucket, accessKey, secretKey, region;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    R2Store(String endpoint, String bucket, String accessKey, String secretKey, String region) {
        URI e = URI.create(endpoint);
        this.endpoint = e.getScheme() + "://" + e.getAuthority(); // some copy the address together with the bucket's name
        this.bucket = bucket;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.region = region;
    }

    @Override
    public void put(String place, Path content, String type) throws IOException {
        close(send("PUT", place, BodyPublishers.ofFile(content), sha256(content), type));
    }

    @Override
    public InputStream get(String place) throws IOException { return send("GET", place, BodyPublishers.noBody(), NOTHING, null).body(); }

    @Override
    public void delete(String place) throws IOException { close(send("DELETE", place, BodyPublishers.noBody(), NOTHING, null)); }

    private static void close(HttpResponse<InputStream> r) throws IOException { r.body().close(); }

    private HttpResponse<InputStream> send(String method, String place, BodyPublisher body, String hash, String type) throws IOException {
        URI uri = URI.create(endpoint + "/" + bucket + "/" + place); // a place has only letters, digits, - . and /
        String time = TIME.format(Instant.now());
        Map<String, String> headers = new TreeMap<>(Map.of("host", uri.getAuthority(), "x-amz-content-sha256", hash, "x-amz-date", time));
        var req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60)).method(method, body);
        headers.forEach((k, v) -> { if (!k.equals("host")) req.header(k, v); }); // Java adds the host itself
        req.header("Authorization", signature(method, uri.getPath(), headers, hash, time, accessKey, secretKey, region));
        if (type != null) req.header("Content-Type", type);
        try {
            var res = http.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
            if (res.statusCode() / 100 == 2) return res;
            try (InputStream in = res.body()) {
                throw new IOException("The file store answered " + res.statusCode() + ": " + new String(in.readNBytes(400), StandardCharsets.UTF_8));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    /** AWS Signature Version 4. headers: sorted, with names in small letters. */
    static String signature(String method, String path, Map<String, String> headers, String hash, String time, String accessKey, String secretKey, String region) {
        String names = String.join(";", headers.keySet()), scope = time.substring(0, 8) + "/" + region + "/s3/aws4_request";
        String request = method + "\n" + path + "\n\n" + headers.entrySet().stream().map(h -> h.getKey() + ":" + h.getValue() + "\n").collect(Collectors.joining()) + "\n" + names + "\n" + hash;
        String text = "AWS4-HMAC-SHA256\n" + time + "\n" + scope + "\n" + HexFormat.of().formatHex(sha256().digest(request.getBytes(StandardCharsets.UTF_8)));
        byte[] key = ("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8);
        for (String part : scope.split("/")) key = hmac(key, part);
        return "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope + ",SignedHeaders=" + names + ",Signature=" + HexFormat.of().formatHex(hmac(key, text));
    }

    private static byte[] hmac(byte[] key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest d = sha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] part = new byte[65536];
            for (int n; (n = in.read(part)) > 0; ) d.update(part, 0, n);
        }
        return HexFormat.of().formatHex(d.digest());
    }
}
