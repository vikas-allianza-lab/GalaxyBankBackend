
package com.abcbank.cbshub.transactions;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.cbshub.common.CbsHubException;

@RestController
@RequestMapping("/api/v1/cbs/sqlserver")
public class TransactionDetailsController {

    private static final Logger log =
            LoggerFactory.getLogger(TransactionDetailsController.class);

    private final TransactionDetailsService transactionDetailsService;

    public TransactionDetailsController(
            TransactionDetailsService transactionDetailsService) {
        this.transactionDetailsService = transactionDetailsService;
    }

    @GetMapping("/transactions")
    public TransactionDetailsService.TransactionPage transactions(

            @RequestParam(name = "branchCode") String branchCode,
            @RequestParam(name = "accountNo", required = false) String accountNo,
            @RequestParam(name = "fromDate", required = false) String fromDate,
            @RequestParam(name = "toDate", required = false) String toDate,
            @RequestParam(name = "page", defaultValue = "0") String page,
            @RequestParam(name = "size", defaultValue = "10") String size) {

        log.info("========== CBS TRANSACTION API ==========");
        log.info("Received branchCode: {}", branchCode);
        log.info("Received accountNo: {}", accountNo);
        log.info("Received fromDate: {}", fromDate);
        log.info("Received toDate: {}", toDate);
        log.info("Received page: {}", page);
        log.info("Received size: {}", size);
        log.info("=========================================");

        return transactionDetailsService.fetch(
                parseInteger("branchCode", branchCode),
                accountNo,
                fromDate,
                toDate,
                parseInteger("page", page),
                parseInteger("size", size)
        );
    }

    private static int parseInteger(String field, String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException | NullPointerException ex) {
            throw new CbsHubException(
                    "INVALID_" + field.toUpperCase(),
                    field + " must be a whole number.",
                    HttpStatus.BAD_REQUEST
            );
        }
    }
}
