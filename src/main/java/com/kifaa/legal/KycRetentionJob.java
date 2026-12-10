package com.kifaa.legal;

import com.kifaa.document.StorageService;
import com.kifaa.kyc.domain.IdentityDocument;
import com.kifaa.kyc.repository.IdentityDocumentRepository;
import com.kifaa.shared.audit.AuditService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fin de la durée de conservation des pièces d'identité : chaque nuit, les fichiers des comptes clôturés depuis plus de
 * KIFAA_KYC_RETENTION_YEARS ans (10 par défaut) sont détruits du stockage. La ligne de la pièce reste (type, empreinte,
 * date de destruction) comme trace ; toute lecture renvoie alors DOCUMENT_PURGED.
 */
@Component
public class KycRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(KycRetentionJob.class);
    private static final int BATCH = 200;

    private final IdentityDocumentRepository documents;
    private final StorageService storage;
    private final AuditService audit;
    private final LegalProperties legal;
    private final Clock clock;

    public KycRetentionJob(IdentityDocumentRepository documents, StorageService storage, AuditService audit,
                           LegalProperties legal, Clock clock) {
        this.documents = documents;
        this.storage = storage;
        this.audit = audit;
        this.legal = legal;
        this.clock = clock;
    }

    @Scheduled(cron = "${kifaa.kyc-retention-cron:0 15 4 * * *}", zone = "Africa/Douala")
    @Transactional
    public int run() {
        Instant now = Instant.now(clock);
        Instant before = now.atZone(ZoneOffset.UTC).minusYears(legal.kycYears()).toInstant();
        int done = 0;
        for (IdentityDocument d : documents.findExpired(before, PageRequest.of(0, BATCH))) {
            try {
                storage.delete(d.getStorageKey());
            } catch (RuntimeException e) {
                log.warn("KYC document {} could not be deleted from storage: {}", d.getId(), e.getMessage());
                continue;
            }
            d.markPurged(now);
            audit.log(null, "KYC_DOCUMENT_PURGED", "IdentityDocument", d.getId(),
                    "retention=" + legal.kycYears() + "y after account closure");
            done++;
        }
        if (done > 0) {
            log.info("{} identity document(s) destroyed at the end of the retention period", done);
        }
        return done;
    }
}
