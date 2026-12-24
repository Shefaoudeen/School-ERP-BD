package com.schoolerp.backend.accounts;

import com.schoolerp.backend.accounts.AccountService.NewAccount;
import com.schoolerp.backend.error.ApiException;
import com.schoolerp.backend.security.AuthUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
class AccountController {
    private static final String USERNAME = "[A-Za-z0-9._@-]{3,80}", PLATFORM = "hasRole('platform')", OFFICE = "hasRole('administration')";

    record NewSchool(@NotBlank @Size(max = 20) String code, @NotBlank @Size(max = 160) String name, @NotNull @Pattern(regexp = USERNAME) String username, @NotBlank @Size(max = 120) String adminName) { }
    record NewLogin(@Pattern(regexp = USERNAME) String username, @NotBlank String portal, @NotBlank String position, @Size(max = 120) String name, @Size(max = 120) String title,
                    String staffId, String studentId, List<String> children) { }
    record Active(@NotNull Boolean active) { }
    record Role(@NotBlank String portal, @NotBlank String position) { }
    record ClassLogins(@NotBlank String classId) { }
    record SchoolName(@NotBlank @Size(max = 160) String name) { }

    private final AccountService accounts;

    AccountController(AccountService accounts) { this.accounts = accounts; }

    @GetMapping("/schools")
    @PreAuthorize(PLATFORM)
    List<Map<String, Object>> schools() { return accounts.schools(); }

    @PostMapping("/schools")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(PLATFORM)
    Map<String, Object> createSchool(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody NewSchool b) {
        return accounts.createSchool(u, b.code(), b.name(), b.username(), b.adminName());
    }

    @PutMapping("/schools/{id}/active")
    @PreAuthorize(PLATFORM)
    void schoolActive(@AuthenticationPrincipal AuthUser u, @PathVariable long id, @Valid @RequestBody Active b) { accounts.setSchoolActive(u, id, b.active()); }

    /** For a school that has lost its password. */
    @GetMapping("/schools/{id}/admins")
    @PreAuthorize(PLATFORM)
    List<Map<String, Object>> admins(@PathVariable long id) { return accounts.admins(id); }

    @PostMapping("/schools/{id}/admins/{login}/reset-password")
    @PreAuthorize(PLATFORM)
    Map<String, Object> resetAdmin(@AuthenticationPrincipal AuthUser u, @PathVariable long id, @PathVariable long login) { return accounts.resetAdmin(u, id, login); }

    @PutMapping("/school/name")
    @PreAuthorize(OFFICE)
    void schoolName(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody SchoolName b) {
        if (!u.position().equals("administrator")) throw ApiException.forbidden("Only the School Administrator can change the name");
        accounts.renameSchool(u, b.name());
    }

    @GetMapping("/logins")
    @PreAuthorize(OFFICE)
    List<Map<String, Object>> logins(@AuthenticationPrincipal AuthUser u) { return accounts.accounts(it(u)); }

    @PostMapping("/logins")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(OFFICE)
    Map<String, Object> create(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody NewLogin b) {
        return accounts.create(it(u), new NewAccount(b.username(), b.portal(), b.position(), b.name(), b.title(), b.staffId(), b.studentId(), b.children()));
    }

    @PostMapping("/logins/for-class")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(OFFICE)
    List<Map<String, Object>> createForClass(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ClassLogins b) { return accounts.createForClass(it(u), b.classId()); }

    @PutMapping("/logins/{id}/active")
    @PreAuthorize(OFFICE)
    void active(@AuthenticationPrincipal AuthUser u, @PathVariable long id, @Valid @RequestBody Active b) { accounts.setActive(it(u), id, b.active()); }

    @PutMapping("/logins/{id}/role")
    @PreAuthorize(OFFICE)
    void role(@AuthenticationPrincipal AuthUser u, @PathVariable long id, @Valid @RequestBody Role b) { accounts.setRole(it(u), id, b.portal(), b.position()); }

    @PostMapping("/logins/{id}/reset-password")
    @PreAuthorize(OFFICE)
    Map<String, Object> resetPassword(@AuthenticationPrincipal AuthUser u, @PathVariable long id) { return accounts.resetPassword(it(u), id); }

    /** Logins are looked after by the IT administrator alone. */
    private static AuthUser it(AuthUser u) {
        if (!u.position().equals("it")) throw ApiException.forbidden("Only the School IT Administrator manages logins");
        return u;
    }
}
