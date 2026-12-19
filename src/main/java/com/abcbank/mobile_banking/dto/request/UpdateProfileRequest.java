
package com.abcbank.mobile_banking.dto.request;

import java.time.LocalDate;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UpdateProfileRequest(

    @Pattern(
        regexp = "Mr\\.|Mrs\\.|Miss|Ms\\.|Dr\\.",
        message = "Title must be Mr., Mrs., Miss, Ms. or Dr."
    )
    String title,

    @Size(min = 1, max = 80)
    @Pattern(
        regexp = "^[\\p{L}][\\p{L} .'-]*$",
        message = "Invalid first name"
    )
    String firstName,

    @Size(max = 80)
    @Pattern(
        regexp = "^$|^[\\p{L}][\\p{L} .'-]*$",
        message = "Invalid middle name"
    )
    String middleName,

    @Size(max = 80)
    @Pattern(
        regexp = "^$|^[\\p{L}][\\p{L} .'-]*$",
        message = "Invalid last name"
    )
    String lastName,

    @Size(min = 1, max = 100)
    String displayName,

    @Past(message = "Date of birth must be in the past")
    LocalDate dob,

    @Email(message = "Enter a valid email address")
    @Size(min = 5, max = 150)
    String email,

    @Size(max = 150)
    String permanentAddressLine1,

    @Size(max = 150)
    String permanentAddressLine2,

    @Size(max = 150)
    String communicationAddressLine1,

    @Size(max = 150)
    String communicationAddressLine2,

    @Pattern(
        regexp = "^$|^[1-9][0-9]{5}$",
        message = "Enter a valid 6-digit pincode"
    )
    String pincode,

    @Size(max = 80)
    String city,

    @Size(max = 80)
    String state,

    @Pattern(
        regexp = "^$|^[6-9][0-9]{9}$",
        message = "Enter a valid 10-digit alternate mobile number"
    )
    String alternateMobileNumber,

    @Size(max = 100)
    String occupation,

    @Size(max = 150)
    String employerCompanyName,

    @Size(max = 100)
    String designation,

    @Size(max = 50)
    String annualIncomeRange,

    @Pattern(
        regexp = "^$|^(Single|Married|Divorced|Widowed)$",
        message = "Invalid marital status"
    )
    String maritalStatus

) {}
