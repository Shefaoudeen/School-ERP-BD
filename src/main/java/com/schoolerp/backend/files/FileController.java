package com.schoolerp.backend.files;

import com.schoolerp.backend.security.AuthUser;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/files")
class FileController {
    private final FileService files;

    FileController(FileService files) { this.files = files; }

    /** Stores a file. It can be seen by nobody else until a record with its id is saved. */
    @PostMapping
    @PreAuthorize("!hasRole('platform')")
    Map<String, Object> save(@AuthenticationPrincipal AuthUser user, @RequestParam("folder") String folder, @RequestParam("file") MultipartFile file, @RequestParam(name = "name", required = false) String name) {
        return files.save(user, folder, file, name == null ? file.getOriginalFilename() : name); // phones encode the name inside the file part
    }

    @PostMapping("/{id}/link")
    @PreAuthorize("!hasRole('platform')")
    Map<String, String> link(@AuthenticationPrincipal AuthUser user, @PathVariable String id) { return Map.of("url", files.link(user, id)); }

    /** The logo of the caller's own school. */
    @GetMapping("/logo")
    @PreAuthorize("!hasRole('platform')")
    Map<String, String> logo(@AuthenticationPrincipal AuthUser user) { return Map.of("picture", files.logo(user.schoolId())); }

    @GetMapping("/logo/{school}")
    @PreAuthorize("hasRole('platform')")
    Map<String, String> logoOf(@PathVariable long school) { return Map.of("picture", files.logo(school)); }

    @PostMapping("/logo/{school}")
    @PreAuthorize("hasRole('platform')")
    void saveLogo(@AuthenticationPrincipal AuthUser user, @PathVariable long school, @RequestParam("file") MultipartFile file) { files.saveLogo(user, school, file); }

    @DeleteMapping("/logo/{school}")
    @PreAuthorize("hasRole('platform')")
    void removeLogo(@AuthenticationPrincipal AuthUser user, @PathVariable long school) { files.removeLogo(user, school); }

    /** Needs no sign-in: the link itself is the key. */
    @GetMapping("/open/{token}")
    ResponseEntity<InputStreamResource> open(@PathVariable String token) {
        var f = files.open(token);
        boolean view = f.type().equals("application/pdf") || f.type().startsWith("image/");
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(f.type())).contentLength(f.size())
            .header(HttpHeaders.CONTENT_DISPOSITION, (view ? ContentDisposition.inline() : ContentDisposition.attachment()).filename(f.name(), StandardCharsets.UTF_8).build().toString())
            .body(new InputStreamResource(f.content()));
    }
}
