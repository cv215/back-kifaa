package com.kifaa.shared.config;

import java.util.Arrays;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Environnement financier de l'instance.
 * SANDBOX : simulation technique, aucune somme réelle ; toutes les écritures sont marquées SANDBOX
 * et l'interface affiche un bandeau permanent « SIMULATION ».
 * Le mode SANDBOX est refusé au démarrage si le profil Spring « prod » est actif (CDC §31).
 */
@Component
public class AppEnvironment {

    public static final String LIVE = "LIVE";
    public static final String SANDBOX = "SANDBOX";

    private final String financialEnvironment;

    public AppEnvironment(KifaaProperties props, Environment springEnv) {
        boolean prod = Arrays.asList(springEnv.getActiveProfiles()).contains("prod");
        boolean sandbox = props.payments().sandboxEnabled();
        if (prod && sandbox) {
            throw new IllegalStateException("Payment SANDBOX cannot be enabled with the 'prod' profile");
        }
        if (sandbox && (props.payments().sandboxWebhookSecret() == null || props.payments().sandboxWebhookSecret().length() < 32)) {
            throw new IllegalStateException("KIFAA_SANDBOX_WEBHOOK_SECRET must be at least 32 characters");
        }
        this.financialEnvironment = sandbox ? SANDBOX : LIVE;
    }

    public String financial() {
        return financialEnvironment;
    }

    public boolean isSandbox() {
        return SANDBOX.equals(financialEnvironment);
    }
}
