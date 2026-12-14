package com.orderpilot.mcp.order;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.orderpilot.mcp.order.OrderModels.OrderDetails;
import com.orderpilot.mcp.order.OrderModels.ReturnReason;
import com.orderpilot.mcp.rules.AppRuleService;

/**
 * Business rules live in code, not in the LLM: the model decides WHEN to call the tool,
 * this class decides WHETHER the return is allowed.
 * The numbers come from the app_rules table (group "returns"), so they change without a rebuild.
 */
@Component
public class ReturnPolicy {

    static final String GROUP = "returns";

    private final AppRuleService rules;

    public ReturnPolicy(AppRuleService rules) {
        this.rules = rules;
    }

    /** Empty = allowed; otherwise the reason it is refused. */
    public Optional<String> refusalReason(OrderDetails order, ReturnReason reason, LocalDate today) {
        if (!"DELIVERED".equals(order.status())) {
            return Optional.of("Only delivered orders can be returned. This order is " + order.status() + ".");
        }
        long daysSinceDelivery = ChronoUnit.DAYS.between(order.deliveredOn(), today);

        if (reason == ReturnReason.DAMAGED || reason == ReturnReason.WRONG_ITEM) {
            int hours = rules.getInt(GROUP, "damage_report_hours");
            if (daysSinceDelivery * 24 > hours) {
                return Optional.of("Damaged or wrong items must be reported within " + hours
                        + " hours of delivery. This order was delivered " + daysSinceDelivery + " days ago.");
            }
            return Optional.empty();
        }

        int window = windowDays(order.productCategory());
        if (daysSinceDelivery > window) {
            return Optional.of("The return window for this item is " + window + " days from delivery. "
                    + "This order was delivered " + daysSinceDelivery + " days ago.");
        }
        return Optional.empty();
    }

    /** Free return shipping for damaged/wrong items; change-of-mind returns pay the configured fee. */
    public BigDecimal deduction(ReturnReason reason) {
        return reason == ReturnReason.CHANGED_MIND
                ? rules.getDecimal(GROUP, "change_of_mind_fee_inr")
                : BigDecimal.ZERO;
    }

    public String deductionReason(ReturnReason reason) {
        return reason == ReturnReason.CHANGED_MIND ? "Return shipping fee for change-of-mind returns" : null;
    }

    public BigDecimal refundAmount(OrderDetails order, ReturnReason reason) {
        return order.totalInr().subtract(deduction(reason));
    }

    /** Refunds above the configured limit need a staff member's approval (human in the loop). */
    public boolean approvalRequired(BigDecimal refund) {
        return refund.compareTo(rules.getDecimal(GROUP, "approval_limit_inr")) > 0;
    }

    /** Category-specific window if one exists (e.g. electronics), otherwise the default. */
    public int windowDays(String productCategory) {
        return rules.getInt(GROUP, "window_days", productCategory);
    }

    /** Human-readable rules, built from the same values that are enforced. */
    public String describe() {
        return """
                Return rules enforced by the OrderPilot order service:
                - Only DELIVERED orders can be returned. One return request per order.
                - Change of mind: within %d days of delivery (%d days for electronics); %s INR is deducted.
                - Damaged or wrong item: report within %d hours of delivery; full refund.
                - Refunds above %s INR are reviewed by a staff member before they are approved.
                """.formatted(windowDays("*"),
                windowDays("electronics"),
                rules.getDecimal(GROUP, "change_of_mind_fee_inr"),
                rules.getInt(GROUP, "damage_report_hours"),
                rules.getDecimal(GROUP, "approval_limit_inr"));
    }
}
