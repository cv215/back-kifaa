package com.kifaa.payment.web;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.payment.provider.SasPayPaymentProvider;
import com.kifaa.payment.provider.UssdCodes;
import com.kifaa.payment.domain.Payment;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.provider.ProviderRegistry;
import com.kifaa.payment.repository.PaymentRepository;
import com.kifaa.payment.service.PaymentService;
import com.kifaa.shared.api.PageResponse;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.service.TransactionService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payments")
@Tag(name = "Payments")
public class PaymentController {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PaymentController.class);

    /** payerPhone : numéro Mobile Money qui paie (facultatif ; par défaut, le téléphone du compte). */
    public record DepositRequest(@Positive @Max(100_000_000_000L) long amount, @NotBlank String method,
                                 @Pattern(regexp = PHONE_REGEX, message = "invalid phone") String payerPhone) {
    }

    /** pin : PIN financier, exigé pour payer une transaction (le dépôt est la seule opération qui ne le demande pas). */
    public record PayTransactionRequest(@NotNull Long transactionId, @NotBlank String method,
                                        @Pattern(regexp = PHONE_REGEX, message = "invalid phone") String payerPhone,
                                        @NotBlank @Pattern(regexp = "^[0-9]{4,6}$") String pin) {
    }

    static final String PHONE_REGEX = "^\\+?[0-9]{8,15}$";

    public record SimulateRequest(@NotNull Outcome outcome) {
    }

    public record PaymentView(String reference, String purpose, Long transactionId, String method, long amount, long fee,
                              long total, String status, String environment, String instructions, String ussdCode, String checkoutUrl,
                              Instant createdAt, Instant confirmedAt, String failureReason) {
    }

    public record MethodsView(List<String> methods, boolean sandbox) {
    }

    private final PaymentService service;
    private final PaymentRepository payments;
    private final TransactionService transactions;
    private final ProviderRegistry providers;
    private final com.kifaa.identityaccess.service.PinService pins;

    public PaymentController(PaymentService service, PaymentRepository payments, TransactionService transactions,
                             ProviderRegistry providers, com.kifaa.identityaccess.service.PinService pins) {
        this.providers = providers;
        this.pins = pins;
        this.service = service;
        this.payments = payments;
        this.transactions = transactions;
    }

    @GetMapping("/methods")
    public MethodsView methods() {
        List<String> m = service.availableMethods();
        return new MethodsView(m, m.contains("SANDBOX"));
    }

    @GetMapping("/deposit-fee")
    public Map<String, Long> depositFee(@RequestParam String method, @RequestParam @Positive long amount) {
        // Dépôt net : le client paie le montant demandé et le reçoit en entier ; les frais du prestataire sont offerts par KIFAA.
        service.checkDeposit(method, amount); // minimum, moyen de paiement et règles financières actives
        return Map.of("amount", amount, "fee", 0L, "total", amount, "credited", amount);
    }

    @PostMapping("/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    public PaymentView deposit(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody DepositRequest r) {
        var init = service.deposit(CurrentUser.id(), checkKey(key), r.amount(), r.method(), r.payerPhone());
        return view(init.payment(), init.instructions(), init.ussdCode());
    }

    @PostMapping("/transaction")
    @ResponseStatus(HttpStatus.CREATED)
    public PaymentView payTransaction(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody PayTransactionRequest r) {
        String idem = checkKey(key);
        pins.verifyPin(CurrentUser.id(), r.pin());
        var init = service.payTransaction(CurrentUser.id(), idem, r.transactionId(), r.method(), r.payerPhone());
        return view(init.payment(), init.instructions(), init.ussdCode());
    }

    @GetMapping
    public PageResponse<PaymentView> mine(@RequestParam(required = false) Long transactionId,
                                          @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "20") int size) {
        Long me = CurrentUser.id();
        if (transactionId != null) {
            transactions.getAsParty(me, transactionId, false); // autorisation objet
            List<PaymentView> list = payments.findByTransactionIdOrderByCreatedAtDesc(transactionId).stream()
                    .map(p -> view(p, null)).toList();
            return new PageResponse<>(list, 0, list.size(), list.size(), 1);
        }
        return PageResponse.of(service.mine(me, PageRequest.of(page, Math.min(size, 100))), p -> view(p, null));
    }

    /** SANDBOX uniquement : simule la réponse signée du prestataire pour une opération de l'utilisateur. */
    @PostMapping("/{reference}/sandbox-simulate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void simulate(@PathVariable String reference, @Valid @RequestBody SimulateRequest r) {
        service.simulate(CurrentUser.id(), reference, r.outcome());
    }

    /**
     * Vérification de l'adresse du webhook (navigateur, ou contrôle du prestataire à la création du webhook) :
     * toujours 200, avec l'état du prestataire. Ne révèle rien d'autre ; les notifications arrivent uniquement en POST signé.
     */
    @GetMapping("/webhooks/{providerCode}")
    public Map<String, String> webhookCheck(@PathVariable String providerCode) {
        boolean active = providers.isActive(providerCode.toUpperCase(Locale.ROOT));
        return Map.of("status", active ? "ready" : "inactive", "method", "POST");
    }

    /** Point d'entrée des notifications prestataires (public ; la signature est vérifiée par l'adaptateur). */
    @PostMapping("/webhooks/{providerCode}")
    public Map<String, String> webhook(@PathVariable String providerCode, @RequestBody(required = false) String rawBody,
                                       HttpServletRequest req) {
        String code = providerCode.toUpperCase(Locale.ROOT);
        if (!providers.isActive(code)) {
            // Prestataire pas encore activé (le secret de signature n'existe qu'après la création du webhook chez lui) :
            // on accuse réception de son contrôle d'adresse, sans rien traiter.
            log.info("[WEBHOOK] {} inactive: notification acknowledged and ignored", code);
            return Map.of("status", "ignored");
        }
        Map<String, String> headers = new HashMap<>();
        for (String name : Collections.list(req.getHeaderNames())) {
            headers.put(name.toLowerCase(Locale.ROOT), req.getHeader(name));
        }
        service.handleWebhook(code, headers, rawBody == null ? "" : rawBody);
        return Map.of("status", "received");
    }

    static String checkKey(String key) {
        if (key == null || !key.matches("^[A-Za-z0-9-]{16,100}$")) {
            throw BusinessException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must be 16-100 chars [A-Za-z0-9-]");
        }
        return key;
    }

    /** Code de validation toujours rappelé tant que le paiement est en attente (retour sur la page, suivi). */
    static PaymentView view(Payment p, String instructions) {
        return view(p, instructions, p.isPending() && SasPayPaymentProvider.CODE.equals(p.getProviderCode())
                && p.getCheckoutUrl() == null ? UssdCodes.forMethod(p.getMethod()) : null);
    }

    private static PaymentView view(Payment p, String instructions, String ussdCode) {
        return new PaymentView(p.getReference(), p.getPurpose(), p.getTransactionId(), p.getMethod(), p.getAmount(),
                p.getFee(), p.expectedTotal(), p.getStatus(), p.getEnvironment(), instructions, ussdCode, p.getCheckoutUrl(), p.getCreatedAt(),
                p.getConfirmedAt(), p.getFailureReason());
    }
}
