package com.datalabel.controller;

import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.security.LocalLoginCondition;
import com.datalabel.security.LocalUserDetailsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.regex.Pattern;

/** Local accounts (standalone, or next to OIDC with the explicit flag): an admin adds a labeler or admin. Admin only. */
@RestController
@RequestMapping("/api/admin/local-users")
@Profile("!debug")
@Conditional(LocalLoginCondition.class)
public class LocalUserController {

    public static final int MIN_PASSWORD = 10;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._@-]{3,64}");
    private static final Logger log = LoggerFactory.getLogger(LocalUserController.class);

    public record NewUser(String username, String password, String role) {}

    private final AppUserRepository users;
    private final PasswordEncoder encoder;

    public LocalUserController(AppUserRepository users, PasswordEncoder encoder) {
        this.users = users;
        this.encoder = encoder;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody NewUser in) {
        if (in == null || in.username() == null || !NAME.matcher(in.username()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "username must be 3-64 letters, digits or . _ @ -");
        }
        if (in.password() == null || in.password().length() < MIN_PASSWORD) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "password must be at least " + MIN_PASSWORD + " characters");
        }
        Role role = switch (in.role() == null ? "" : in.role().trim().toLowerCase()) {
            case "admin" -> Role.ADMIN;
            case "labeler" -> Role.WORKER;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "role must be admin or labeler");
        };
        if (users.findByUsername(in.username()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "username is taken");
        }
        AppUser u = users.save(AppUser.builder().username(in.username())
                .passwordHash(encoder.encode(in.password())).role(role).build());
        log.info("local account created user={} role={}", u.getUsername(), role);
        return Map.of("id", u.getId(), "username", u.getUsername(), "role", u.getRole(),
                "loginable", LocalUserDetailsService.loginable(u));
    }
}
