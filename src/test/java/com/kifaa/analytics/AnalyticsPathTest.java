package com.kifaa.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AnalyticsPathTest {

    @Test
    void pathsAreNormalizedAndAnonymised() {
        assertThat(AnalyticsService.normalizePath("/")).isEqualTo("/");
        assertThat(AnalyticsService.normalizePath("/app/transactions/123?tab=x#y")).isEqualTo("/app/transactions/:id");
        assertThat(AnalyticsService.normalizePath("/Pricing/")).isEqualTo("/pricing");
        assertThat(AnalyticsService.normalizePath("/reset/3f2b1c9a-55aa-4b1c-9d2e-001122334455")).isEqualTo("/reset/:id");
        assertThat(AnalyticsService.normalizePath("/admin/users")).isNull();
        assertThat(AnalyticsService.normalizePath("https://evil.example/")).isNull();
        assertThat(AnalyticsService.normalizePath(null)).isNull();
    }

    @Test
    void referrerKeepsExternalHostOnly() {
        assertThat(AnalyticsService.referrerHost("https://www.Google.com/search?q=kifaa", "kifaa.cm")).isEqualTo("google.com");
        assertThat(AnalyticsService.referrerHost("https://kifaa.cm/pricing", "kifaa.cm:443")).isNull();
        assertThat(AnalyticsService.referrerHost("http://localhost:4200/", "x")).isNull();
        assertThat(AnalyticsService.referrerHost("not a url", "x")).isNull();
        assertThat(AnalyticsService.referrerHost("", "x")).isNull();
    }
}
