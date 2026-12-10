package com.kifaa.transaction.service;

import com.kifaa.transaction.domain.TransactionStatus;
import com.kifaa.transaction.repository.TransactionRepository;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Libération après le délai de sécurité. Chaque transaction est traitée dans sa propre transaction SQL. */
@Component
public class ReleaseJob {

    private static final Logger log = LoggerFactory.getLogger(ReleaseJob.class);

    private final TransactionRepository transactions;
    private final TransactionService service;
    private final Clock clock;

    public ReleaseJob(TransactionRepository transactions, TransactionService service, Clock clock) {
        this.transactions = transactions;
        this.service = service;
        this.clock = clock;
    }

    @Scheduled(cron = "${kifaa.transaction.release-job-cron}")
    public void run() {
        for (Long id : transactions.findReleasable(TransactionStatus.RECEIVED, Instant.now(clock))) {
            try {
                if (service.releaseIfEligible(id)) {
                    log.info("Transaction {} released", id);
                }
            } catch (RuntimeException e) {
                log.error("Release failed for transaction {}: {}", id, e.getMessage());
            }
        }
    }
}
