package com.ai.walmartads.finance;

import com.ai.walmartads.inventory.application.ParentLifecycleService;
import com.ai.walmartads.shared.api.ApiResponse;
import com.ai.walmartads.finance.FinanceCommissionRuleService.Rule;
import com.ai.walmartads.finance.FinanceCommissionRuleService.RuleInput;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/finance")
public class FinanceController {

    private final FinanceAnalyticsService analyticsService;
    private final FinanceCommissionRuleService commissionRuleService;
    private final ParentLifecycleService parentLifecycleService;

    public FinanceController(FinanceAnalyticsService analyticsService,
                             FinanceCommissionRuleService commissionRuleService,
                             ParentLifecycleService parentLifecycleService) {
        this.analyticsService = analyticsService;
        this.commissionRuleService = commissionRuleService;
        this.parentLifecycleService = parentLifecycleService;
    }

    @GetMapping("/overview")
    public ApiResponse<FinanceAnalyticsService.OverviewPayload> overview(
            @RequestParam(required = false) String startMonth,
            @RequestParam(required = false) String endMonth,
            @RequestParam(defaultValue = "true") boolean includeEstimate,
            @RequestParam(required = false) LocalDate customStartDate,
            @RequestParam(required = false) LocalDate customEndDate,
            @RequestParam(required = false) BigDecimal exchangeRate,
            @RequestParam(required = false) BigDecimal offsiteFeeCny
    ) {
        return ApiResponse.ok(analyticsService.overview(
                startMonth,
                endMonth,
                includeEstimate,
                customStartDate,
                customEndDate,
                exchangeRate,
                offsiteFeeCny
        ));
    }

    @GetMapping("/custom-range")
    public ApiResponse<FinanceAnalyticsService.CustomRangePayload> customRange(
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(defaultValue = "true") boolean onlySettledAdDays,
            @RequestParam(defaultValue = "true") boolean preferManualOnLowSample,
            @RequestParam(required = false) Integer minRefundSoldSample,
            @RequestParam(required = false) BigDecimal exchangeRate,
            @RequestParam(required = false) BigDecimal offsiteFeeCny
    ) {
        return ApiResponse.ok(analyticsService.customRange(
                startDate,
                endDate,
                onlySettledAdDays,
                preferManualOnLowSample,
                minRefundSoldSample,
                exchangeRate,
                offsiteFeeCny
        ));
    }

    @GetMapping("/styles/{parentSku}")
    public ApiResponse<FinanceAnalyticsService.StyleDetailPayload> styleDetail(
            @PathVariable String parentSku,
            @RequestParam(defaultValue = "true") boolean includeEstimate,
            @RequestParam(required = false) String targetEstimateMonth,
            @RequestParam(required = false) LocalDate customStartDate,
            @RequestParam(required = false) LocalDate customEndDate,
            @RequestParam(required = false) BigDecimal exchangeRate,
            @RequestParam(required = false) BigDecimal offsiteFeeCny
    ) {
        return ApiResponse.ok(analyticsService.styleDetail(parentSku, includeEstimate, targetEstimateMonth,
                customStartDate, customEndDate, exchangeRate, offsiteFeeCny));
    }

    @PatchMapping("/styles/{parentSku}/clearance")
    public ApiResponse<ClearanceUpdate> updateStyleClearance(
            @PathVariable String parentSku,
            @RequestBody ClearancePatch patch
    ) {
        if (patch == null || patch.clearance() == null) {
            throw new IllegalArgumentException("clearance is required");
        }
        String normalized = parentSku == null ? "" : parentSku.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("款号不能为空");
        }
        ParentLifecycleService.LifecycleView view = parentLifecycleService.update(normalized, patch.clearance(), null);
        return ApiResponse.ok(new ClearanceUpdate(normalized, view.clearance()));
    }

    @GetMapping("/commission-rules")
    public ApiResponse<List<Rule>> commissionRules() {
        return ApiResponse.ok(commissionRuleService.list());
    }

    @PostMapping("/commission-rules")
    public ApiResponse<List<Rule>> saveCommissionRules(@RequestBody List<RuleInput> rules) {
        return ApiResponse.ok(commissionRuleService.save(rules));
    }

    @DeleteMapping("/commission-rules/{id}")
    public ApiResponse<List<Rule>> removeCommissionRule(@PathVariable long id) {
        return ApiResponse.ok(commissionRuleService.remove(id));
    }

    public record ClearancePatch(Boolean clearance) {
    }

    public record ClearanceUpdate(String parentSku, boolean manualClearance) {
    }
}
