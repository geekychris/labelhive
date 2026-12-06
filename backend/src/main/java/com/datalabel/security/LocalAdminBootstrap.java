package com.datalabel.security;

import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.controller.LocalUserController;
import com.datalabel.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Standalone first run: when no local account can sign in, create the admin
 * ({@code LOCAL_ADMIN_USERNAME}, default {@code admin}). The password is
 * {@code LOCAL_ADMIN_PASSWORD(_FILE)}, or a random one logged once, at startup. Never touches an
 * existing account.
 */
public class LocalAdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LocalAdminBootstrap.class);

    private final AppUserRepository users;
    private final PasswordEncoder encoder;
    private final LocalLoginProperties props;

    public LocalAdminBootstrap(AppUserRepository users, PasswordEncoder encoder, LocalLoginProperties props) {
        this.users = users;
        this.encoder = encoder;
        this.props = props;
    }

    @Override public void run(ApplicationArguments args) { bootstrap(); }

    void bootstrap() {
        if (users.existsByPasswordHashNotStartingWith("!")) return;
        String name = props.getAdminUsername();
        if (users.findByUsername(name).isPresent()) {
            log.error("No local account can sign in, and the name '{}' is taken by another account. "
                    + "Set LOCAL_ADMIN_USERNAME to a free name.", name);
            return;
        }
        String password = props.resolvedAdminPassword();
        boolean generated = password.isBlank();
        if (generated) {
            byte[] b = new byte[18];
            new SecureRandom().nextBytes(b);
            password = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        } else if (password.length() < LocalUserController.MIN_PASSWORD) {
            log.error("LOCAL_ADMIN_PASSWORD is shorter than {} characters; no local admin was created.",
                    LocalUserController.MIN_PASSWORD);
            return;
        }
        try {
            users.save(AppUser.builder().username(name).passwordHash(encoder.encode(password)).role(Role.ADMIN).build());
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // Another replica started at the same time and created the account first.
            log.info("Local admin '{}' was created by another instance; nothing to do", name);
            return;
        }
        if (generated) {
            log.warn("Created local admin '{}' with the generated password {} (shown once; "
                    + "set LOCAL_ADMIN_PASSWORD to choose your own)", name, password);
        } else {
            log.info("Created local admin '{}'", name);
        }
    }
}
