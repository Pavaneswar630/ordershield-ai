package com.ordershield.saga.service;

import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.MoneyPaise;
import com.ordershield.saga.domain.RiskTier;
import org.springframework.stereotype.Component;

/**
 * Deterministic policy gate enforcing human-in-the-loop approval tiers.
 * LLM outputs can never downgrade an APPROVAL_REQUIRED action to AUTO_SAFE.
 */
@Component
public class RiskPolicyEvaluator {

    public RiskDecision evaluate(ActionType requestedAction, MoneyPaise amount, boolean returnRequired) {
        if (requestedAction == ActionType.SAGA_COMPENSATION) {
            return new RiskDecision(
                    ActionType.SAGA_COMPENSATION,
                    RiskTier.APPROVAL_REQUIRED,
                    "Stuck saga compensation requires OPS_LEAD approval before reversing captured payment."
            );
        }

        if (requestedAction == ActionType.NO_RETURN_REFUND || !returnRequired) {
            return new RiskDecision(
                    ActionType.NO_RETURN_REFUND,
                    RiskTier.APPROVAL_REQUIRED,
                    "Full refund without physical item return requires OPS_LEAD approval."
            );
        }

        if (amount.isGreaterThan(MoneyPaise.AUTO_REFUND_THRESHOLD)) {
            return new RiskDecision(
                    ActionType.HIGH_VALUE_REFUND,
                    RiskTier.APPROVAL_REQUIRED,
                    "Refund " + amount.formatInr() + " exceeds the ₹5,000.00 auto-execution threshold."
            );
        }

        return new RiskDecision(
                ActionType.STANDARD_REFUND,
                RiskTier.AUTO_SAFE,
                "Standard return-backed refund " + amount.formatInr() + " is within ₹5,000.00 AUTO_SAFE threshold."
        );
    }

    /** Stops refunds being split into small requests to stay under the auto-approval limit. */
    public RiskDecision applyCumulativeLimit(RiskDecision decision, long alreadyRefundedPaise, MoneyPaise amount) {
        long total = Math.addExact(alreadyRefundedPaise, amount.value());
        if (decision.requiresApproval() || total <= MoneyPaise.AUTO_REFUND_THRESHOLD.value()) {
            return decision;
        }
        return new RiskDecision(
                ActionType.HIGH_VALUE_REFUND,
                RiskTier.APPROVAL_REQUIRED,
                "Total refunds on this order would exceed the ₹5,000.00 auto-execution threshold."
        );
    }

    public record RiskDecision(ActionType resolvedAction, RiskTier riskTier, String reason) {
        public boolean requiresApproval() {
            return riskTier == RiskTier.APPROVAL_REQUIRED;
        }
    }
}
