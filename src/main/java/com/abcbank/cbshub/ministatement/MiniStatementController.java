
package com.abcbank.cbshub.ministatement;

import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.cbshub.ministatement.MiniStatementService.MiniStatementResponse;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@Validated
@RequestMapping("/api/v1/cbs/sqlserver")
public class MiniStatementController {

    private final MiniStatementService miniStatementService;

    public MiniStatementController(
            MiniStatementService miniStatementService) {
        this.miniStatementService = miniStatementService;
    }

    /**
     * Fetch the latest 10 transactions for a customer's account.
     */
    @GetMapping("/mini-statement")
    public ResponseEntity<MiniStatementResponse> getMiniStatement(

            @RequestParam
            @NotBlank(message = "customerNo is required")
            @Pattern(
                regexp = "\\d{1,9}",
                message = "customerNo must contain 1 to 9 digits"
            )
            String customerNo,

            @RequestParam
            @NotBlank(message = "accountNo is required")
            @Size(
                max = 64,
                message = "accountNo must not exceed 64 characters"
            )
            String accountNo) {

        MiniStatementResponse response =
                miniStatementService.fetch(customerNo, accountNo);

        return ResponseEntity.ok(response);
    }
}
