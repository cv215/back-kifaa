package com.kifaa.ledger.web;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.ledger.service.WalletService;
import com.kifaa.ledger.service.WalletService.Balances;
import com.kifaa.ledger.service.WalletService.HistoryLine;
import com.kifaa.shared.api.PageResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallet")
@Tag(name = "Wallet")
public class WalletController {

    private final WalletService wallet;

    public WalletController(WalletService wallet) {
        this.wallet = wallet;
    }

    @GetMapping("/balances")
    public Balances balances() {
        return wallet.balances(CurrentUser.id());
    }

    @GetMapping("/history")
    public PageResponse<HistoryLine> history(@RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        return wallet.history(CurrentUser.id(), PageRequest.of(page, Math.min(size, 100)));
    }
}
