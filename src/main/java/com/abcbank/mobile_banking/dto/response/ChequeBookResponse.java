
package com.abcbank.mobile_banking.dto.response;

import java.time.OffsetDateTime;

public record ChequeBookResponse(
    Long id,
    String referenceNo,
    String reqStatus,
    String accountNo,
    Integer noOfLeaves,
    String delivery,
    OffsetDateTime createdOn,
    String message
) {}