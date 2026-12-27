package com.lumenbank.credit.web.dto;

import com.lumenbank.credit.domain.Decision;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record DecisionRequest(
        @NotNull(message = "Decision is required.")
        Decision decision,

        @NotBlank(message = "A decision reason is required.")
        @Size(min = 3, max = 500, message = "Reason must contain 3 to 500 characters.")
        String reason) {
}
