package com.lumenbank.credit.web.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

public record CreateCreditRequest(
        @NotNull(message = "Amount is required.")
        @DecimalMin(value = "1000", message = "Amount must be at least MAD 1,000.")
        @DecimalMax(value = "500000", message = "Amount must not exceed MAD 500,000.")
        @Digits(integer = 6, fraction = 2, message = "Amount may have at most 2 decimal places.")
        BigDecimal amount,

        @NotNull(message = "Duration is required.")
        @Min(value = 6, message = "Duration must be at least 6 months.")
        @Max(value = 84, message = "Duration must not exceed 84 months.")
        Integer durationMonths) {
}
