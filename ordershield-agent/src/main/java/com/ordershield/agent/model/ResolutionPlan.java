package com.ordershield.agent.model;

import com.ordershield.saga.domain.RiskTier;

import java.util.List;

/**
 * Structured output contract returned by OrderShield AI dispute resolution agent.
 */
public record ResolutionPlan(
        String orderId,
        String disputeType,
        String recommendedAction,
        long refundAmountPaise,
        String refundFormatted,
        RiskTier riskTier,
        boolean requiresApproval,
        String approvalTicketId,
        List<String> policyCitations,
        String rationale,
        String customerMessage,
        List<String> nextSteps,
        int piiRedactionsApplied,
        String aiEngine,
        List<String> toolCalls
) {
}
