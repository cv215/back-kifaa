package com.kifaa.payout;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.identityaccess.service.PinService;
import com.kifaa.shared.api.PageResponse;
import com.kifaa.shared.error.BusinessException;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payouts")
@Tag(name = "Payouts")
public class PayoutController {

    public record DestinationRequest(@NotBlank String method, @NotBlank @Size(max = 200) String holderName,
                                     @NotBlank @Size(max = 40) String account) {
    }

    public record VerifyRequest(@NotBlank @Pattern(regexp = "^[0-9]{6}$") String code) {
    }

    public record PayoutRequest(@NotNull Long destinationId, @Positive @Max(100_000_000_000L) long amount,
                                @NotBlank @Pattern(regexp = "^[0-9]{4,6}$") String pin) {
    }

    public record DirectCodeRequest(@NotBlank String method, @NotBlank @Size(max = 40) String account,
                                    @Positive @Max(100_000_000_000L) long amount,
                                    @NotBlank @Pattern(regexp = "^[0-9]{4,6}$") String pin) {
    }

    public record DirectPayoutRequest(@NotBlank String method, @NotBlank @Size(max = 40) String account,
                                      @Positive @Max(100_000_000_000L) long amount,
                                      @NotBlank @Pattern(regexp = "^[0-9]{6}$") String code,
                                      @Size(max = 200) String holderName) {
    }

    public record DestinationView(Long id, String method, String holderName, String accountMasked, boolean verified,
                                  boolean primary, Instant createdAt) {
    }

    public record PayoutView(String reference, long amount, long fee, Long realAmount, Long debited, String status, Long destinationId,
                             Instant createdAt, String failureReason) {
    }

    private final PayoutService service;
    private final PinService pins;

    public PayoutController(PayoutService service, PinService pins) {
        this.service = service;
        this.pins = pins;
    }

    @GetMapping("/destinations")
    public List<DestinationView> destinations() {
        return service.destinations(CurrentUser.id()).stream().map(PayoutController::view).toList();
    }

    @PostMapping("/destinations")
    @ResponseStatus(HttpStatus.CREATED)
    public DestinationView add(@Valid @RequestBody DestinationRequest r) {
        return view(service.addDestination(CurrentUser.id(), r.method(), r.holderName(), r.account()));
    }

    @PostMapping("/destinations/{id}/verify")
    public DestinationView verify(@PathVariable Long id, @Valid @RequestBody VerifyRequest r) {
        return view(service.verifyDestination(CurrentUser.id(), id, r.code()));
    }

    @PutMapping("/destinations/{id}/primary")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void primary(@PathVariable Long id) {
        service.setPrimary(CurrentUser.id(), id);
    }

    @DeleteMapping("/destinations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(@PathVariable Long id) {
        service.disable(CurrentUser.id(), id);
    }

    /**
     * Aperçu d'un retrait (moteur financier) pour une coordonnée enregistrée (destinationId) ou un moyen (retrait direct) :
     * MP, commission Notch Pay, MR, retenue de 1 %, montant débité, solde après, refus éventuel. SP n'est jamais exposé.
     */
    @GetMapping("/fee")
    public PayoutService.WithdrawalQuote fee(@RequestParam(required = false) Long destinationId,
                                             @RequestParam(required = false) String method, @RequestParam @Positive long amount) {
        return destinationId != null ? service.quote(CurrentUser.id(), destinationId, amount)
                : service.quoteForMethod(CurrentUser.id(), method == null ? "" : method, amount);
    }

    /** Retrait direct, étape 1 : PIN vérifié, puis code de confirmation envoyé par e-mail. */
    @PostMapping("/direct/code")
    public Map<String, String> directCode(@Valid @RequestBody DirectCodeRequest r) {
        Long me = CurrentUser.id();
        pins.verifyPin(me, r.pin());
        String sentTo = service.sendDirectCode(me, r.method(), r.account(), r.amount());
        return Map.of("channel", "EMAIL", "sentTo", sentTo);
    }

    /** Retrait direct, étape 2 : le code reçu par e-mail confirme le retrait vers ce numéro et ce montant. */
    @PostMapping("/direct")
    @ResponseStatus(HttpStatus.CREATED)
    public PayoutView direct(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody DirectPayoutRequest r) {
        if (key == null || !key.matches("^[A-Za-z0-9-]{16,100}$")) {
            throw BusinessException.badRequest("INVALID_IDEMPOTENCY_KEY", "Invalid Idempotency-Key");
        }
        Long me = CurrentUser.id();
        var replay = service.findByIdempotency(me, key);
        if (replay.isPresent()) {
            BusinessException.requireSameRequest(replay.get().getAmount() == r.amount());
            return view(replay.get()); // requête rejouée : pas de second retrait ni de second usage du code
        }
        service.verifyDirectCode(me, r.method(), r.account(), r.amount(), r.code());
        return view(service.requestDirect(me, key, r.method(), r.account(), r.amount(), r.holderName()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PayoutView request(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody PayoutRequest r) {
        if (key == null || !key.matches("^[A-Za-z0-9-]{16,100}$")) {
            throw BusinessException.badRequest("INVALID_IDEMPOTENCY_KEY", "Invalid Idempotency-Key");
        }
        Long me = CurrentUser.id();
        pins.verifyPin(me, r.pin());
        Payout p = service.request(me, key, r.destinationId(), r.amount());
        return view(p);
    }

    @GetMapping
    public PageResponse<PayoutView> mine(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(service.mine(CurrentUser.id(), PageRequest.of(page, Math.min(size, 100))), PayoutController::view);
    }

    static DestinationView view(PayoutDestination d) {
        return new DestinationView(d.getId(), d.getMethod(), d.getHolderName(), d.getAccountMasked(), d.isVerified(),
                d.isPrimary(), d.getCreatedAt());
    }

    static PayoutView view(Payout p) {
        return new PayoutView(p.getReference(), p.getAmount(), p.getFee(), p.getRealAmount(), p.getDebitedAmount(), p.getStatus(),
                p.getDestinationId(), p.getCreatedAt(), p.getFailureReason());
    }
}
