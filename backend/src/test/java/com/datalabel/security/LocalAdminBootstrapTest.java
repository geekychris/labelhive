package com.datalabel.security;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.repository.AppUserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LocalAdminBootstrapTest {

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private AppUserRepository users;
    private LocalLoginProperties props;
    private ListAppender<ILoggingEvent> lines;

    @BeforeEach void setup() {
        users = mock(AppUserRepository.class);
        when(users.existsByPasswordHashNotStartingWith("!")).thenReturn(false);
        when(users.findByUsername(any())).thenReturn(Optional.empty());
        when(users.save(any(AppUser.class))).thenAnswer(i -> i.getArgument(0));
        props = new LocalLoginProperties();
        lines = new ListAppender<>();
        lines.start();
        ((Logger) LoggerFactory.getLogger(LocalAdminBootstrap.class)).addAppender(lines);
    }

    @AfterEach void detach() { ((Logger) LoggerFactory.getLogger(LocalAdminBootstrap.class)).detachAppender(lines); }

    private List<String> logged() { return lines.list.stream().map(ILoggingEvent::getFormattedMessage).toList(); }

    @Test void aConfiguredPasswordCreatesTheAdminAndIsNeverLogged() {
        props.setAdminPassword("a-long-enough-password");
        new LocalAdminBootstrap(users, encoder, props).bootstrap();

        verify(users).save(argThat(u -> u.getUsername().equals("admin") && u.getRole() == Role.ADMIN
                && encoder.matches("a-long-enough-password", u.getPasswordHash())));
        assertThat(logged()).hasSize(1);
        assertThat(logged().get(0)).doesNotContain("a-long-enough-password");
    }

    @Test void aGeneratedPasswordIsLoggedExactlyOnceAndWorks() {
        new LocalAdminBootstrap(users, encoder, props).bootstrap();

        org.mockito.ArgumentCaptor<AppUser> saved = org.mockito.ArgumentCaptor.forClass(AppUser.class);
        verify(users).save(saved.capture());
        assertThat(logged()).hasSize(1);
        Matcher m = Pattern.compile("generated password (\\S+) ").matcher(logged().get(0));
        assertThat(m.find()).isTrue();
        assertThat(encoder.matches(m.group(1), saved.getValue().getPasswordHash())).isTrue();
        assertThat(m.group(1)).hasSizeGreaterThanOrEqualTo(20);
    }

    @Test void nothingIsCreatedWhenSomeoneCanAlreadySignIn() {
        when(users.existsByPasswordHashNotStartingWith("!")).thenReturn(true);
        new LocalAdminBootstrap(users, encoder, props).bootstrap();
        verify(users, never()).save(any());
        assertThat(logged()).isEmpty();
    }

    @Test void aTakenNameIsNotTakenOver() {
        when(users.findByUsername("admin")).thenReturn(Optional.of(AppUser.builder().username("admin").passwordHash("!oidc").build()));
        new LocalAdminBootstrap(users, encoder, props).bootstrap();
        verify(users, never()).save(any());
        assertThat(logged().get(0)).contains("LOCAL_ADMIN_USERNAME");
    }

    @Test void aTooShortConfiguredPasswordCreatesNothing() {
        props.setAdminPassword("short");
        new LocalAdminBootstrap(users, encoder, props).bootstrap();
        verify(users, never()).save(any());
    }

    @Test void onlyRowsWithARealHashAndARoleCanSignIn() {
        assertThat(LocalUserDetailsService.loginable(AppUser.builder().passwordHash("!oidc").role(Role.ADMIN).build())).isFalse();
        assertThat(LocalUserDetailsService.loginable(AppUser.builder().passwordHash("$2a$x").build())).isFalse();
        assertThat(LocalUserDetailsService.loginable(AppUser.builder().passwordHash("$2a$x").role(Role.WORKER).build())).isTrue();
    }
}
