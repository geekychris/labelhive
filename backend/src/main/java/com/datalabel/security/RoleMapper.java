package com.datalabel.security;

import com.datalabel.domain.Role;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.*;

/**
 * The provider's role claim to this app's two roles, to Spring authorities and to the
 * stored {@link Role}. The claim name ({@code OIDC_ROLE_CLAIM}, a dotted path is allowed)
 * and the map ({@code OIDC_ROLE_MAP}, {@code providerRole=appRole,...}) are settings.
 *
 * <ul>
 *   <li>{@code admin}   → {@code ROLE_ADMIN} (+ {@code ROLE_WORKER}: admins may label too); app role ADMIN</li>
 *   <li>{@code labeler} → {@code ROLE_LABELER} + {@code ROLE_WORKER}; app role WORKER</li>
 * </ul>
 * With no map the provider's names are this app's names. Once a map is set it
 * replaces that default, so nothing is granted that the map does not name.
 * Unmapped roles are ignored; a user with no mapped role is refused at sign-in.
 */
public final class RoleMapper {

    public static final String ADMIN = "admin";
    public static final String LABELER = "labeler";
    public static final List<String> KNOWN = List.of(ADMIN, LABELER);

    private final String claim;
    private final Map<String, String> map;   // lower-cased provider role -> app role

    public RoleMapper(String claim, String roleMap) {
        this.claim = (claim == null || claim.isBlank()) ? "roles" : claim.trim();
        this.map = parse(roleMap);
    }

    public RoleMapper(OidcProperties p) { this(p.getRoleClaim(), p.getRoleMap()); }

    /** The default mapper: claim {@code roles}, {@code admin} and {@code labeler} as they are. */
    public RoleMapper() { this("roles", ""); }

    private static Map<String, String> parse(String spec) {
        Map<String, String> out = new LinkedHashMap<>();
        if (spec == null || spec.isBlank()) {
            out.put(ADMIN, ADMIN);
            out.put(LABELER, LABELER);
            return out;
        }
        for (String entry : spec.split(",")) {
            if (entry.isBlank()) continue;
            int eq = entry.indexOf('=');
            String from = eq < 0 ? "" : entry.substring(0, eq).trim();
            String to = eq < 0 ? "" : entry.substring(eq + 1).trim().toLowerCase(Locale.ROOT);
            if (from.isEmpty() || !KNOWN.contains(to)) {
                throw new IllegalStateException("OIDC_ROLE_MAP entry '" + entry.trim()
                        + "' is not providerRole=appRole with appRole one of " + KNOWN);
            }
            out.put(from.toLowerCase(Locale.ROOT), to);
        }
        if (out.isEmpty()) throw new IllegalStateException("OIDC_ROLE_MAP has no entries");
        return out;
    }

    public String claimName() { return claim; }

    /** The claim's value in {@code claims}: the literal key first (claim names may contain dots), then a dotted path. */
    public Object claimValue(Map<String, Object> claims) {
        if (claims == null) return null;
        if (claims.containsKey(claim)) return claims.get(claim);
        Object cur = claims;
        for (String part : claim.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) return null;
            cur = m.get(part);
        }
        return cur;
    }

    /** The app roles the token's claims grant: read the claim, then {@link #knownRoles(Object)}. */
    public List<String> rolesFrom(Map<String, Object> claims) { return knownRoles(claimValue(claims)); }

    /** The app roles ({@code admin}, {@code labeler}) for a claim value (a JSON array, or a space/comma string), ordered. */
    public List<String> knownRoles(Object claimValue) {
        Collection<?> raw;
        if (claimValue instanceof Collection<?> c) raw = c;
        else if (claimValue instanceof String s) raw = List.of(s.trim().split("[,\\s]+"));
        else raw = List.of();
        Set<String> out = new TreeSet<>();
        for (Object o : raw) {
            if (o == null) continue;
            String mapped = map.get(o.toString().trim().toLowerCase(Locale.ROOT));
            if (mapped != null) out.add(mapped);
        }
        return List.copyOf(out);
    }

    public static Set<GrantedAuthority> authorities(List<String> appRoles) {
        Set<GrantedAuthority> out = new LinkedHashSet<>();
        for (String r : appRoles) {
            out.add(new SimpleGrantedAuthority("ROLE_" + r.toUpperCase(Locale.ROOT)));
            out.add(new SimpleGrantedAuthority("ROLE_WORKER"));
        }
        return out;
    }

    /** The authorities of a stored role (local accounts). */
    public static Set<GrantedAuthority> authoritiesFor(Role role) {
        return authorities(fromAppRole(role));
    }

    /** The app-side role stored on the user record; null when no known role. */
    public static Role appRole(List<String> appRoles) {
        if (appRoles.contains(ADMIN)) return Role.ADMIN;
        if (appRoles.contains(LABELER)) return Role.WORKER;
        return null;
    }

    /** The app role names a stored role corresponds to (local accounts and debug mode). */
    public static List<String> fromAppRole(Role role) {
        if (role == null) return List.of();
        return role == Role.ADMIN ? List.of(ADMIN) : List.of(LABELER);
    }
}
