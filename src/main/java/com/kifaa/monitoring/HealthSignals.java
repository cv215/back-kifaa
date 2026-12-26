package com.kifaa.monitoring;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Signaux remontés par l'application elle-même : erreurs serveur (500) et résultat des envois d'e-mails.
 * Gardés en mémoire (les plus récents seulement) : ils servent au contrôle de santé et à l'écran des administrateurs.
 */
@Component
public class HealthSignals {

    private static final int MAX_ERRORS = 200;
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+");
    private static final Pattern DIGITS = Pattern.compile("\\b\\d{6,}\\b");

    public record ServerError(Instant at, String method, String path, String type, String message, String reference) {
    }

    public record MailOutcome(Instant at, boolean ok, String reason) {
    }

    private final Clock clock;
    private final Deque<ServerError> errors = new ArrayDeque<>();
    private final Deque<MailOutcome> mails = new ArrayDeque<>();
    private long totalErrors;

    public HealthSignals(Clock clock) {
        this.clock = clock;
    }

    public synchronized void serverError(String method, String path, Throwable ex, String reference) {
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String msg = root.getMessage() == null ? "" : root.getMessage();
        errors.addFirst(new ServerError(Instant.now(clock), method, path == null ? "" : clip(path, 200),
                root.getClass().getSimpleName(), clip(sanitize(msg), 300), reference));
        totalErrors++;
        while (errors.size() > MAX_ERRORS) {
            errors.removeLast();
        }
    }

    public synchronized void mailSent() {
        mail(new MailOutcome(Instant.now(clock), true, null));
    }

    public synchronized void mailFailed(String reason) {
        mail(new MailOutcome(Instant.now(clock), false, clip(sanitize(reason == null ? "" : reason), 300)));
    }

    public synchronized List<ServerError> recentErrors(int max) {
        return errors.stream().limit(max).toList();
    }

    public synchronized int errorsSince(Instant since) {
        int n = 0;
        for (ServerError e : errors) {
            if (e.at().isBefore(since)) {
                break;
            }
            n++;
        }
        return n;
    }

    public synchronized long totalErrors() {
        return totalErrors;
    }

    public synchronized List<MailOutcome> recentMails() {
        return new ArrayList<>(mails);
    }

    private void mail(MailOutcome o) {
        mails.addFirst(o);
        while (mails.size() > 20) {
            mails.removeLast();
        }
    }

    /** Pas d'adresse e-mail ni de longue suite de chiffres (téléphone, numéro de compte) à l'écran. */
    static String sanitize(String s) {
        return DIGITS.matcher(EMAIL.matcher(s).replaceAll("***@***")).replaceAll("******");
    }

    private static String clip(String s, int max) {
        return s.length() > max ? s.substring(0, max - 1) + "…" : s;
    }
}
