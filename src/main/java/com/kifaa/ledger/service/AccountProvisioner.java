package com.kifaa.ledger.service;

import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.domain.LedgerAccount;
import com.kifaa.ledger.repository.LedgerAccountRepository;
import java.time.Clock;
import java.time.Instant;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Création paresseuse et sûre en concurrence des comptes du grand livre. */
@Component
public class AccountProvisioner {

    private final LedgerAccountRepository accounts;
    private final Clock clock;

    public AccountProvisioner(LedgerAccountRepository accounts, Clock clock) {
        this.accounts = accounts;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void ensure(String code, Long ownerUserId, AccountKind kind, String env) {
        if (accounts.findByCode(code).isPresent()) {
            return;
        }
        try {
            accounts.saveAndFlush(new LedgerAccount(code, ownerUserId, kind, env, Instant.now(clock)));
        } catch (DataIntegrityViolationException alreadyCreatedConcurrently) {
            // une autre requête a créé le compte : rien à faire
        }
    }
}
