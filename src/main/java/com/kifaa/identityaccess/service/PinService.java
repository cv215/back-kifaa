package com.kifaa.identityaccess.service;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** PIN financier : distinct du mot de passe, haché, verrouillé après échecs répétés. */
@Service
public class PinService {

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final AuditService audit;
    private final KifaaProperties props;
    private final Clock clock;

    public PinService(UserRepository users, PasswordEncoder encoder, AuditService audit, KifaaProperties props, Clock clock) {
        this.users = users;
        this.encoder = encoder;
        this.audit = audit;
        this.props = props;
        this.clock = clock;
    }

    @Transactional
    public void setPin(Long userId, String currentPassword, String pin) {
        User u = users.findById(userId).orElseThrow();
        if (!encoder.matches(currentPassword, u.getPasswordHash())) {
            throw BusinessException.badRequest("INVALID_CURRENT_PASSWORD", "Current password is incorrect");
        }
        if (isTrivial(pin)) {
            throw BusinessException.badRequest("PIN_TOO_WEAK", "PIN is too easy to guess");
        }
        u.setPinHash(encoder.encode(pin));
        u.registerPinSuccess();
        u.touch(Instant.now(clock));
        audit.log(userId, "PIN_SET", "User", userId, null);
    }

    /** Transaction indépendante : un échec est compté même si l'opération financière est annulée. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = BusinessException.class)
    public void verifyPin(Long userId, String pin) {
        Instant now = Instant.now(clock);
        User u = users.findById(userId).orElseThrow();
        if (u.getPinHash() == null) {
            throw BusinessException.unprocessable("PIN_NOT_SET", "Financial PIN is not set");
        }
        if (u.isPinLocked(now)) {
            throw new BusinessException("PIN_LOCKED", HttpStatus.LOCKED, "PIN temporarily locked");
        }
        if (pin == null || !encoder.matches(pin, u.getPinHash())) {
            u.registerPinFailure(props.security().maxFailedLogins(), props.security().lockMinutes(), now);
            audit.log(userId, "PIN_FAILED", "User", userId, null);
            throw BusinessException.badRequest("INVALID_PIN", "Invalid PIN");
        }
        u.registerPinSuccess();
    }

    static boolean isTrivial(String pin) {
        if (pin.chars().distinct().count() == 1) {
            return true;
        }
        String asc = "0123456789";
        String desc = "9876543210";
        return asc.contains(pin) || desc.contains(pin);
    }
}
