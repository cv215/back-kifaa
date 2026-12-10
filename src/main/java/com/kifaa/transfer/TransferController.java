package com.kifaa.transfer;

import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.identityaccess.service.PinService;
import com.kifaa.shared.api.PageResponse;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transfer.TransferService.Preview;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/transfers")
@Tag(name = "Transfers")
public class TransferController {

    public record PreviewRequest(@NotBlank @Size(max = 20) String recipientCode, @Positive @Max(100_000_000_000L) long amount) {
    }

    public record TransferRequest(@NotBlank @Size(max = 20) String recipientCode, @Positive @Max(100_000_000_000L) long amount,
                                  @NotBlank @Pattern(regexp = "^[0-9]{4,6}$") String pin) {
    }

    public record TransferView(String reference, String direction, String counterpartyCode, long amount, long senderFee,
                               long recipientFee, String status, Instant createdAt) {
    }

    private final TransferService service;
    private final PinService pins;
    private final UserRepository users;

    public TransferController(TransferService service, PinService pins, UserRepository users) {
        this.service = service;
        this.pins = pins;
        this.users = users;
    }

    @PostMapping("/preview")
    public Preview preview(@Valid @RequestBody PreviewRequest r) {
        return service.preview(CurrentUser.id(), r.recipientCode(), r.amount());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TransferView execute(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody TransferRequest r) {
        if (key == null || !key.matches("^[A-Za-z0-9-]{16,100}$")) {
            throw BusinessException.badRequest("INVALID_IDEMPOTENCY_KEY", "Invalid Idempotency-Key");
        }
        Long me = CurrentUser.id();
        pins.verifyPin(me, r.pin());
        return view(service.execute(me, key, r.recipientCode(), r.amount()), me);
    }

    @GetMapping
    public PageResponse<TransferView> mine(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        Long me = CurrentUser.id();
        return PageResponse.of(service.mine(me, PageRequest.of(page, Math.min(size, 100))), t -> view(t, me));
    }

    private TransferView view(Transfer t, Long me) {
        boolean out = t.getSenderUserId().equals(me);
        Long other = out ? t.getRecipientUserId() : t.getSenderUserId();
        return new TransferView(t.getReference(), out ? "OUT" : "IN",
                users.findById(other).map(u -> u.getUserCode()).orElse("?"), t.getAmount(), t.getSenderFee(),
                t.getRecipientFee(), t.getStatus(), t.getCreatedAt());
    }
}
