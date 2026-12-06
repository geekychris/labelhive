package com.datalabel.controller;

import com.datalabel.domain.AppUser;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.security.CurrentUser;
import com.datalabel.security.RoleMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final CurrentUser currentUser;
    private final AppUserRepository users;
    private final RoleMapper roleMapper;

    public AuthController(CurrentUser currentUser, AppUserRepository users, RoleMapper roleMapper) {
        this.currentUser = currentUser; this.users = users; this.roleMapper = roleMapper;
    }

    @GetMapping("/me")
    public Map<String, Object> me(HttpServletRequest req) {
        AppUser u = currentUser.resolve(req);
        if (u == null) return Map.of("authenticated", false, "debug", currentUser.isDebugMode());
        Map<String, Object> m = new java.util.LinkedHashMap<>(MeController.describe(u, currentUser.isDebugMode(), roleMapper));
        m.put("authenticated", true);
        return m;
    }

    /** Debug-only: list seeded users so the UI can offer a switcher. */
    @GetMapping("/debug-users")
    public List<Map<String, Object>> debugUsers() {
        if (!currentUser.isDebugMode()) return List.of();
        return users.findAll().stream().map(u -> Map.<String, Object>of(
                "id", u.getId(), "username", u.getUsername(), "role", u.getRole()
        )).toList();
    }
}
