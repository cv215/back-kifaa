package com.kifaa.identityaccess.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Chaque nuit : anonymise les comptes dont le délai de grâce de 30 jours est écoulé (un compte par transaction). */
@Component
public class AccountDeletionJob {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionJob.class);
    private final AccountDeletionService service;

    public AccountDeletionJob(AccountDeletionService service) {
        this.service = service;
    }

    @Scheduled(cron = "${kifaa.account-deletion-cron:0 45 3 * * *}", zone = "Africa/Douala")
    public void run() {
        int done = 0;
        for (Long id : service.due()) {
            try {
                if (service.purge(id)) {
                    done++;
                }
            } catch (RuntimeException e) {
                log.warn("Account {} could not be closed: {}", id, e.getMessage());
            }
        }
        if (done > 0) {
            log.info("{} account(s) closed after the deletion grace period", done);
        }
    }
}
