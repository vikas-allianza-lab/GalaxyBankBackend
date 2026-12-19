
package com.abcbank.mobile_banking.dto.response;

import java.time.LocalDate;

public record ProfileResponse(

    String customerId,
    String title,
    String firstName,
    String middleName,
    String lastName,
    String fullName,
    String displayName,
    LocalDate dob,
    String mobile,
    String email,
    String kycStatus,

    // Customer profile details
    String gender,
    String address,

    // Permanent address
    String permanentAddressLine1,
    String permanentAddressLine2,

    // Communication address
    String communicationAddressLine1,
    String communicationAddressLine2,

    // Location details
    String pincode,
    String city,
    String state,

    // Additional contact
    String alternateMobileNumber,

    // Employment details
    String occupation,
    String employerCompanyName,
    String designation,
    String annualIncomeRange,
    String maritalStatus

) {}
