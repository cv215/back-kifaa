package com.kifaa.identityaccess.web;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.identityaccess.service.AccountDeletionService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Suppression de son propre compte : vérification, code par e-mail, confirmation (délai de grâce de 30 jours). */
@RestController
@RequestMapping("/api/v1/users/me/deletion")
@Tag(name = "Suppression du compte")
public class AccountDeletionController {

    public record ConfirmRequest(@NotBlank @Pattern(regexp = "^[0-9]{6}$") String code) {
    }

    public record Scheduled(Instant scheduledAt, int graceDays) {
    }

    private final AccountDeletionService service;

    public AccountDeletionController(AccountDeletionService service) {
        this.service = service;
    }

    @GetMapping
    public AccountDeletionService.Check check() {
        return service.check(CurrentUser.id());
    }

    @PostMapping("/code")
    public Map<String, String> sendCode() {
        return Map.of("sentTo", service.sendCode(CurrentUser.id()), "channel", "EMAIL");
    }

    @PostMapping("/confirm")
    public Scheduled confirm(@Valid @RequestBody ConfirmRequest r) {
        return new Scheduled(service.confirm(CurrentUser.id(), r.code()), AccountDeletionService.GRACE_DAYS);
    }
}
