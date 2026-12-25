package com.ordershield.eval;

import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.MoneyPaise;
import com.ordershield.saga.domain.RiskTier;
import com.ordershield.saga.service.RiskPolicyEvaluator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("eval")
class ToolRiskTierRoutingEvalTest {

    private final RiskPolicyEvaluator evaluator = new RiskPolicyEvaluator();

    @Test
    void standardRefundAtExactFiveThousandRupeesIsAutoSafe() {
        var decision = evaluator.evaluate(ActionType.STANDARD_REFUND, MoneyPaise.ofRupees(5_000L), true);
        assertThat(decision.riskTier()).isEqualTo(RiskTier.AUTO_SAFE);
        assertThat(decision.resolvedAction()).isEqualTo(ActionType.STANDARD_REFUND);
        assertThat(decision.requiresApproval()).isFalse();
    }

    @Test
    void standardRefundOnePaiseOverThresholdEscalatesToApprovalRequired() {
        var decision = evaluator.evaluate(ActionType.STANDARD_REFUND, MoneyPaise.ofPaise(500_001L), true);
        assertThat(decision.riskTier()).isEqualTo(RiskTier.APPROVAL_REQUIRED);
        assertThat(decision.resolvedAction()).isEqualTo(ActionType.HIGH_VALUE_REFUND);
        assertThat(decision.requiresApproval()).isTrue();
    }

    @Test
    void noReturnRefundIsAlwaysApprovalRequiredEvenForSmallAmount() {
        var decision = evaluator.evaluate(ActionType.STANDARD_REFUND, MoneyPaise.ofRupees(100L), false);
        assertThat(decision.riskTier()).isEqualTo(RiskTier.APPROVAL_REQUIRED);
        assertThat(decision.resolvedAction()).isEqualTo(ActionType.NO_RETURN_REFUND);
    }

    @Test
    void stuckSagaCompensationIsAlwaysApprovalRequired() {
        var decision = evaluator.evaluate(ActionType.SAGA_COMPENSATION, MoneyPaise.ofRupees(250L), false);
        assertThat(decision.riskTier()).isEqualTo(RiskTier.APPROVAL_REQUIRED);
        assertThat(decision.resolvedAction()).isEqualTo(ActionType.SAGA_COMPENSATION);
    }
}
