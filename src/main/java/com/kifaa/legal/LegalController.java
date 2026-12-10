package com.kifaa.legal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Informations légales publiques (mentions légales, CGU, confidentialité). */
@RestController
@RequestMapping("/api/v1/public/legal")
public class LegalController {

    private static final Logger log = LoggerFactory.getLogger(LegalController.class);
    private final LegalProperties legal;
    private final com.kifaa.shared.config.KifaaProperties props;

    public LegalController(LegalProperties legal, com.kifaa.shared.config.KifaaProperties props) {
        this.legal = legal;
        this.props = props;
    }

    @GetMapping
    public Map<String, Object> info() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("companyName", v(legal.companyName()));
        m.put("legalForm", v(legal.legalForm()));
        m.put("shareCapital", v(legal.shareCapital()));
        m.put("headOffice", v(legal.headOffice()));
        m.put("rccm", v(legal.rccm()));
        m.put("taxId", v(legal.taxId()));
        m.put("email", v(legal.email()));
        m.put("phone", v(legal.phone()));
        m.put("publicationDirector", v(legal.publicationDirector()));
        m.put("dataProtectionEmail", v(legal.dataProtectionEmail() == null || legal.dataProtectionEmail().isBlank()
                ? legal.email() : legal.dataProtectionEmail()));
        m.put("hostingProvider", v(legal.hostingProvider()));
        m.put("hostingAddress", v(legal.hostingAddress()));
        m.put("authorization", v(legal.authorization()));
        m.put("kycRetentionYears", legal.kycYears());
        m.put("termsVersion", LegalProperties.TERMS_VERSION);
        // Valeurs réellement appliquées par l'application, citées dans les CGU et la politique de confidentialité
        m.put("securityWindowHours", props.transaction().securityWindowHours());
        m.put("minWithdrawal", com.kifaa.payout.PayoutService.MIN_AMOUNT);
        m.put("deletionGraceDays", com.kifaa.identityaccess.service.AccountDeletionService.GRACE_DAYS);
        m.put("visitRetentionDays", com.kifaa.analytics.AnalyticsService.RETENTION_DAYS);
        m.put("backupRetentionDays", legal.backupRetentionDays() == null ? 14 : legal.backupRetentionDays());
        m.put("complete", missing().isEmpty());
        return m;
    }

    /** Signale au démarrage les mentions obligatoires encore absentes (art. 30 de la loi n° 2010/021). */
    @EventListener(ApplicationReadyEvent.class)
    public void warnIfIncomplete() {
        List<String> miss = missing();
        if (!miss.isEmpty()) {
            log.warn("Mentions légales incomplètes : renseignez {} dans le .env avant la mise en ligne", miss);
        }
    }

    List<String> missing() {
        List<String> out = new ArrayList<>();
        check(out, legal.companyName(), "KIFAA_LEGAL_COMPANY_NAME");
        check(out, legal.headOffice(), "KIFAA_LEGAL_HEAD_OFFICE");
        check(out, legal.rccm(), "KIFAA_LEGAL_RCCM");
        check(out, legal.taxId(), "KIFAA_LEGAL_TAX_ID");
        check(out, legal.email(), "KIFAA_LEGAL_EMAIL");
        check(out, legal.phone(), "KIFAA_LEGAL_PHONE");
        check(out, legal.hostingProvider(), "KIFAA_LEGAL_HOSTING_PROVIDER");
        return out;
    }

    private static void check(List<String> out, String value, String name) {
        if (value == null || value.isBlank()) {
            out.add(name);
        }
    }

    private static String v(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
