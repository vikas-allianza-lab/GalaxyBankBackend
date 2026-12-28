
package com.abcbank.cbshub.balance;

import com.abcbank.cbshub.common.ApiResponse;
import com.abcbank.cbshub.common.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/cbs/sqlserver")
public class AccountBalanceController {

    private final AccountBalanceService balanceService;

    public AccountBalanceController(
            AccountBalanceService balanceService) {
        this.balanceService = balanceService;
    }

    @GetMapping("/balance")
    public ApiResponse<AccountBalanceService.AccountBalance> getBalance(
            @RequestParam String accountNo,
            @RequestParam(required = false) Integer userId,
            @RequestParam Integer branchNo,
            HttpServletRequest request) {

        return ApiResponse.success(
                "Account balance retrieved and portal balance updated successfully.",
                balanceService.fetch(accountNo, userId, branchNo),
                request.getHeader("X-Tenant-Code"),
                "SQLSERVER",
                GlobalExceptionHandler.correlationId(request)
        );
    }
}
