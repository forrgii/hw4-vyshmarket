package ru.hse.vyshmarket.payments;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hse.vyshmarket.contract.AccountView;

import java.math.BigDecimal;
import java.util.UUID;

@RestController
final class AccountController {
    private final AccountService service;

    AccountController(AccountService service) {
        this.service = service;
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    AccountView create(@RequestHeader("X-User-Id") UUID userId) {
        return service.create(userId);
    }

    @PostMapping("/accounts/topups")
    AccountView topUp(@RequestHeader("X-User-Id") UUID userId, @RequestBody TopUpRequest request) {
        return service.topUp(userId, request.amount());
    }

    @GetMapping("/accounts/balance")
    AccountView balance(@RequestHeader("X-User-Id") UUID userId) {
        return service.balance(userId);
    }

    record TopUpRequest(BigDecimal amount) { }
}
