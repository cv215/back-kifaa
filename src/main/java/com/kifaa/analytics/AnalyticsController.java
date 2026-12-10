package com.kifaa.analytics;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Audience du site : enregistrement anonyme des pages vues (public) et statistiques (console). */
@RestController
@Tag(name = "Analytics")
public class AnalyticsController {

    private final AnalyticsService analytics;

    public AnalyticsController(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    /** Page vue. Répond toujours 204 : rien n'indique au client si l'entrée a été retenue. */
    @PostMapping("/api/v1/public/visits")
    public ResponseEntity<Void> visit(@RequestBody(required = false) AnalyticsService.VisitInput in, HttpServletRequest req) {
        String country = analytics.geoEnabled() ? req.getHeader(analytics.countryHeader()) : null;
        String city = analytics.geoEnabled() && !analytics.cityHeader().isEmpty() ? req.getHeader(analytics.cityHeader()) : null;
        analytics.record(in, req.getHeader("User-Agent"), req.getHeader("Host"), country, city);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/v1/admin/analytics")
    @PreAuthorize("hasAuthority('DASHBOARD_ADMIN')")
    public Map<String, Object> stats(@RequestParam(defaultValue = "30") int days) {
        return analytics.stats(days);
    }
}
