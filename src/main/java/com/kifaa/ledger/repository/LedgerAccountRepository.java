package com.kifaa.ledger.repository;

import com.kifaa.ledger.domain.LedgerAccount;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerAccountRepository extends JpaRepository<LedgerAccount, Long> {

    Optional<LedgerAccount> findByCode(String code);

    List<LedgerAccount> findByOwnerUserIdAndEnvironment(Long ownerUserId, String environment);

    /** Verrou exclusif, dans l'ordre des id, pour éviter les interblocages entre mouvements concurrents. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from LedgerAccount a where a.code in :codes order by a.id asc")
    List<LedgerAccount> lockByCodes(@Param("codes") Collection<String> codes);
}
