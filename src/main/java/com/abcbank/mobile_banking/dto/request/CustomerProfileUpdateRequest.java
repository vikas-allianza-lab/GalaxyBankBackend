
package com.abcbank.mobile_banking.dto.request;

import java.time.LocalDate;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CustomerProfileUpdateRequest(

    // Personal details

    @Pattern(
        regexp = "^$|Mr\\.|Mrs\\.|Miss|Ms\\.|Dr\\.",
        message = "Invalid title"
    )
    String title,

    @Size(max = 80)
    @Pattern(
        regexp = "^$|^[\\p{L}][\\p{L} .'-]*$",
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

    @Past(message = "Date of birth must be in the past")
    LocalDate dob,

    @Email(message = "Enter a valid email address")
    @Size(max = 254)
    String email,

    // Existing customer profile details

    @NotBlank(message = "Gender is required")
    @Pattern(
        regexp = "(?i)Female|Male|Other",
        message = "Gender must be Female, Male or Other"
    )
    String gender,

    @NotBlank(message = "Address is required")
    @Size(max = 300, message = "Address cannot exceed 300 characters")
    String address,

    // Permanent address

    @Size(max = 150)
    String permanentAddressLine1,

    @Size(max = 150)
    String permanentAddressLine2,

    // Communication address

    @Size(max = 150)
    String communicationAddressLine1,

    @Size(max = 150)
    String communicationAddressLine2,

    // Location details

    @NotBlank(message = "City is required")
    @Size(max = 100)
    String city,

    @NotBlank(message = "State is required")
    @Size(max = 80)
    String state,

    @NotBlank(message = "Pincode is required")
    @Pattern(
        regexp = "^[0-9]{6}$",
        message = "Pincode must contain exactly 6 digits"
    )
    String pincode,

    // Additional contact details

    @Pattern(
        regexp = "^$|^[6-9][0-9]{9}$",
        message = "Enter a valid 10-digit alternate mobile number"
    )
    String alternateMobileNumber,

    // Employment details

    @Size(max = 100)
    String occupation,

    @Size(max = 150)
    String employerCompanyName,

    @Size(max = 100)
    String designation,

    @Size(max = 50)
    String annualIncomeRange,

    // Marital status

    @Pattern(
        regexp = "^$|(?i)Single|Married|Divorced|Widowed",
        message = "Invalid marital status"
    )
    String maritalStatus

) {}
