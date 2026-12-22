package com.abcbank.cbshub.balance;

import com.abcbank.cbshub.common.ApiResponse;
import com.abcbank.cbshub.common.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/cbs/sqlserver")
public class AccountBalanceController {

    private final AccountBalanceService balanceService;

    public AccountBalanceController(AccountBalanceService balanceService) {
        this.balanceService = balanceService;
    }

    @GetMapping("/balance")
    public ApiResponse<AccountBalanceService.AccountBalance> getBalance(
            @RequestParam String accountNo,
            HttpServletRequest request) {

        return ApiResponse.success(
                "Account balance retrieved successfully.",
                balanceService.fetch(accountNo),
                request.getHeader("X-Tenant-Code"),
                "SQLSERVER",
                GlobalExceptionHandler.correlationId(request)
        );
    }
}