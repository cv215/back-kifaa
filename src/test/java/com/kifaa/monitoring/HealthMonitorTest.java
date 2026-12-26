package com.kifaa.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.monitoring.HealthMonitor.Check;
import com.kifaa.monitoring.HealthMonitor.Snapshot;
import com.kifaa.notification.NotificationSender;
import com.kifaa.notification.push.WebPushService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class HealthMonitorTest {

    private final Instant t0 = Instant.parse("2026-12-26T10:00:00Z");
    private NotificationSender sender;
    private HealthMonitor monitor;

    @BeforeEach
    void setUp() {
        sender = mock(NotificationSender.class);
        Clock clock = Clock.fixed(t0, ZoneOffset.UTC);
        monitor = new HealthMonitor(mock(JdbcTemplate.class), new HealthSignals(clock), sender, mock(WebPushService.class),
                new ObjectMapper(), clock, true, true, 10, "Africa/Douala");
        monitor.recipients = List.of(new HealthMonitor.Recipient(1L, "admin@example.test"));
    }

    private Snapshot snap(String code, String status, int minute) {
        return new Snapshot(t0.plusSeconds(60L * minute), status, List.of(new Check(code, status, "", "détail " + status)), 5, 0, 40, 10);
    }

    @Test
    void opensAfterTwoBadChecksThenResolvesAndAlertsEachTime() {
        monitor.track(snap("MAIL", HealthMonitor.DEGRADED, 0), t0);
        assertThat(monitor.openIncidents()).isEmpty();
        verify(sender, never()).sendEmail(anyString(), anyString(), anyString());

        monitor.track(snap("MAIL", HealthMonitor.DEGRADED, 1), t0.plusSeconds(60));
        assertThat(monitor.openIncidents()).hasSize(1);
        verify(sender, times(1)).sendEmail(eq("admin@example.test"), contains("Alerte"), anyString());

        monitor.track(snap("MAIL", HealthMonitor.DOWN, 2), t0.plusSeconds(120));
        assertThat(monitor.openIncidents().get(0).severity).isEqualTo(HealthMonitor.CRITICAL);
        verify(sender, times(1)).sendEmail(eq("admin@example.test"), contains("Aggravation"), anyString());

        monitor.track(snap("MAIL", HealthMonitor.UP, 3), t0.plusSeconds(180));
        assertThat(monitor.openIncidents()).isEmpty();
        verify(sender, times(1)).sendEmail(eq("admin@example.test"), contains("Résolu"), anyString());
    }

    @Test
    void databaseDownOpensImmediately() {
        monitor.track(snap("DATABASE", HealthMonitor.DOWN, 0), t0);
        assertThat(monitor.openIncidents()).hasSize(1);
        verify(sender).sendEmail(eq("admin@example.test"), contains("PANNE"), contains("détail DOWN"));
    }

    @Test
    void sanitizesPersonalData() {
        assertThat(HealthSignals.sanitize("refusé pour jean.dupont@mail.cm au 699123456"))
                .doesNotContain("jean.dupont").doesNotContain("699123456");
    }
}
