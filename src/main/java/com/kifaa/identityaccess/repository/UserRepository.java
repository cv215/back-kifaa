package com.kifaa.identityaccess.repository;

import com.kifaa.identityaccess.domain.User;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmailIgnoreCase(String email);

    Optional<User> findByPhone(String phone);

    Optional<User> findByUserCode(String userCode);

    Optional<User> findByReferralCode(String referralCode);

    boolean existsByEmailIgnoreCase(String email);

    boolean existsByPhone(String phone);

    boolean existsByUserCode(String userCode);

    boolean existsByReferralCode(String referralCode);

    /** Tableau de bord : dates d'inscription des clients (hors personnel) depuis {@code since}. */
    @Query("select u.createdAt from User u where u.createdAt >= :since "
            + "and u.accountType <> com.kifaa.identityaccess.domain.User.AccountType.STAFF")
    java.util.List<java.time.Instant> signupsSince(@Param("since") java.time.Instant since);

    @Query("select u.accountType, count(u) from User u group by u.accountType")
    java.util.List<Object[]> countByAccountType();

    @Query("select count(u) > 0 from User u join u.roles r where r.code = :roleCode")
    boolean existsWithRole(@Param("roleCode") String roleCode);

    @Query("select u from User u where lower(u.email) like :pattern or u.phone like :pattern or upper(u.userCode) like upper(:pattern)"
            + " or exists (select p.id from UserProfile p where p.userId = u.id and (lower(concat(coalesce(p.firstName, ''), ' ', coalesce(p.lastName, ''))) like :pattern"
            + " or lower(concat(coalesce(p.lastName, ''), ' ', coalesce(p.firstName, ''))) like :pattern))")
    Page<User> search(@Param("pattern") String pattern, Pageable pageable);

    /** Comptes dont le délai de grâce de suppression est écoulé. */
    java.util.List<User> findTop100ByStatusAndDeletionScheduledAtLessThanEqual(User.Status status, java.time.Instant now);
}
