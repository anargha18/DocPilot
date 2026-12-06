package com.docpilot.api.controller;

import com.docpilot.api.dto.AiUsageResponse;
import com.docpilot.api.service.AiUsageQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/ai-usage")
@RequiredArgsConstructor
@Tag(name = "Admin AI usage", description = "Model calls, tokens, cost and failures (requires ROLE_ADMIN)")
public class AdminAiUsageController {

    private final AiUsageQueryService aiUsageQueryService;

    @Operation(summary = "AI usage over the last days",
            description = "Totals per operation and model from ai_invocations, plus the most recent failed calls.",
            security = @SecurityRequirement(name = "BearerAuth"))
    @GetMapping
    public AiUsageResponse usage(
            @Parameter(description = "Period in days, 1 to 90 (default 7)")
            @RequestParam(value = "days", defaultValue = "7") int days) {
        return aiUsageQueryService.usage(days);
    }
}
