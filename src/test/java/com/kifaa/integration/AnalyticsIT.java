package com.kifaa.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.UserSession;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.security.JwtService;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.identityaccess.service.StaffAdminService;
import com.kifaa.identityaccess.service.UserSummaryAssembler;
import com.kifaa.identityaccess.web.AuthDtos.RegisterRequest;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Audience du site (pages vues anonymes) et inscriptions par pays / ville, via HTTP. */
@SpringBootTest(properties = "kifaa.analytics.country-header=CF-IPCountry")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class AnalyticsIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("kifaa")
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
    }

    static final String UA = "Mozilla/5.0 (Windows NT 10.0) Chrome/130";

    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired StaffAdminService staff;
    @Autowired UserRepository users;
    @Autowired UserSessionRepository sessions;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate jdbc;

    private void visit(String visitor, String path, String referrer, String ua, String country) throws Exception {
        var req = post("/api/v1/public/visits").contentType(MediaType.APPLICATION_JSON).header("User-Agent", ua)
                .content("{\"visitorId\":\"" + visitor + "\",\"path\":\"" + path + "\",\"referrer\":" + (referrer == null ? "null" : "\"" + referrer + "\"")
                        + ",\"language\":\"fr-CM\",\"device\":\"MOBILE\",\"authenticated\":false}");
        if (country != null) {
            req.header("CF-IPCountry", country);
        }
        mvc.perform(req).andExpect(status().isNoContent());
    }

    private void register(User.AccountType type, String country, String city) {
        String s = UUID.randomUUID().toString().substring(0, 8);
        auth.register(new RegisterRequest(type, "T", "U", "+2376" + (10000000 + Math.abs(s.hashCode() % 89999999)), country, city,
                "a" + s + "@example.test", "Password123", "fr", null, type == User.AccountType.BUSINESS ? "Ets " + s : null,
                "dev-" + s, null, true), "127.0.0.1", "it");
    }

    private String adminToken() {
        Long id = staff.createStaff(null, "an" + UUID.randomUUID().toString().substring(0, 6) + "@kifaa.test",
                "+2376" + (50000000 + (int) (Math.random() * 9_000_000)), "S", "A", Set.of("ADMIN")).id();
        var u = users.findById(id).orElseThrow();
        var s = sessions.save(new UserSession(id, "h" + UUID.randomUUID(), "dev", "127.0.0.1", "it", Instant.now(),
                Instant.now().plusSeconds(3600)));
        return "Bearer " + jwt.issueAccessToken(id, u.getUserCode(), s.getId(),
                UserSummaryAssembler.permissionCodes(u), UserSummaryAssembler.roleCodes(u), false);
    }

    @Test
    void visitsAndSignupsAreCountedWithoutPersonalData() throws Exception {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        visit(a, "/", "https://www.google.com/search?q=kifaa", UA, "CM");
        visit(a, "/", null, UA, "CM");                       // doublon immédiat : ignoré
        visit(a, "/pricing", null, UA, "CM");                // même visite
        visit(a, "/app/transactions/42", null, UA, "CM");    // identifiant masqué
        visit(b, "/", "https://facebook.com/x", UA, "SN");
        visit(UUID.randomUUID().toString(), "/", null, "Googlebot/2.1", null);  // robot : ignoré
        visit("pas-un-id", "/", null, UA, null);                                  // identifiant invalide : ignoré
        visit(UUID.randomUUID().toString(), "/admin/users", null, UA, null);      // console : hors audience

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM site_visits", Long.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM site_visits WHERE visitor_hash = ?", Long.class, a)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM site_visits WHERE path = '/app/transactions/:id'", Long.class)).isEqualTo(1);

        register(User.AccountType.INDIVIDUAL, "CM", "Douala");
        register(User.AccountType.INDIVIDUAL, "CM", " douala ");
        register(User.AccountType.BUSINESS, "CM", "Yaoundé");
        register(User.AccountType.INDIVIDUAL, "SN", "Dakar");

        String token = adminToken();
        mvc.perform(get("/api/v1/admin/analytics?days=30").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days").value(30))
                .andExpect(jsonPath("$.visits.current.visitors").value(2))
                .andExpect(jsonPath("$.visits.current.sessions").value(2))
                .andExpect(jsonPath("$.visits.current.pageViews").value(4))
                .andExpect(jsonPath("$.visits.geoEnabled").value(true))
                .andExpect(jsonPath("$.visits.countries[0].country").value("CM"))
                .andExpect(jsonPath("$.visits.sources[?(@.source == 'google.com')].sessions").value(1))
                .andExpect(jsonPath("$.visits.daily.length()").value(30))
                .andExpect(jsonPath("$.signups.totals.total").value(4))
                .andExpect(jsonPath("$.signups.totals.business").value(1))
                .andExpect(jsonPath("$.signups.byCountry[0].country").value("CM"))
                .andExpect(jsonPath("$.signups.byCountry[0].total").value(3))
                .andExpect(jsonPath("$.signups.byCountry[0].cities").value(2))
                .andExpect(jsonPath("$.signups.byCity[0].total").value(2))   // « Douala » et « douala » regroupés
                .andExpect(jsonPath("$.signups.byCity[0].country").value("CM"));

        // Sans la permission tableau de bord : refusé.
        mvc.perform(get("/api/v1/admin/analytics")).andExpect(status().isUnauthorized());
    }
}
