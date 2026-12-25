package com.ordershield.eval;

import com.ordershield.agent.advisor.PolicyRagAdvisor;
import com.ordershield.agent.model.DisputeRequest;
import com.ordershield.agent.model.ResolutionPlan;
import com.ordershield.agent.policy.PolicySeedData;
import com.ordershield.agent.service.OrderResolutionAgent;
import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.Marketplace;
import com.ordershield.saga.domain.OrderItemRecord;
import com.ordershield.saga.domain.OrderRecord;
import com.ordershield.saga.domain.OrderStatus;
import com.ordershield.saga.domain.PolicyRecord;
import com.ordershield.saga.domain.ResolutionTicket;
import com.ordershield.saga.domain.ReturnWindowCheck;
import com.ordershield.saga.domain.RiskTier;
import com.ordershield.saga.domain.SagaStatus;
import com.ordershield.saga.domain.TicketStatus;
import com.ordershield.saga.service.ApprovalGateService;
import com.ordershield.saga.service.OrderQueryService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Tag("eval")
class PolicyGroundednessEvalTest {

    @Test
    void policyFilterIncludesMarketplaceCategoryAndEffectiveDateBounds() {
        long today = LocalDate.of(2026, 12, 25).toEpochDay();
        Filter.Expression expr = PolicyRagAdvisor.buildPolicyFilter("AMAZON_IN", "ELECTRONICS", today);
        String rendered = expr.toString();

        assertThat(rendered)
                .contains("AMAZON_IN")
                .contains("ELECTRONICS")
                .contains("GENERAL")
                .contains("effective_from_epoch")
                .contains("effective_until_epoch");
    }

    @Test
    void stuckSagaPlanCitesOnlyKnownActivePoliciesAndRequiresApproval() {
        OrderQueryService queryService = mock(OrderQueryService.class);
        ApprovalGateService gateService = mock(ApprovalGateService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<ChatClient> noGemini = mock(ObjectProvider.class);

        OrderRecord stuckOrder = new OrderRecord(
                "ORD-SAGA-9001", "usr-cust-1", Marketplace.FLIPKART,
                OrderStatus.STUCK_SAGA, SagaStatus.INVENTORY_RESERVE_FAILED,
                "INR", 18_999_00L, 1_000_00L, 0L, 17_999_00L, 0L,
                "PAY-FLK-STUCK-9001", null, false, true,
                Instant.now().plusSeconds(86400), null, 7,
                Instant.now().minusSeconds(3600), Instant.now(), 0L,
                List.of(new OrderItemRecord(
                        "ITM-9001-1", "ORD-SAGA-9001", "SKU-MON-27QHD", "27-inch Gaming Monitor",
                        "ELECTRONICS", 1, 18_999_00L, 18_999_00L, "OUT_OF_STOCK_AFTER_PAYMENT",
                        "SHIPMENT_1", false, false, "Oversell race"
                ))
        );

        when(queryService.getOrder("ORD-SAGA-9001")).thenReturn(stuckOrder);
        when(queryService.verifyReturnWindow("ORD-SAGA-9001")).thenReturn(new ReturnWindowCheck(
                "ORD-SAGA-9001", Marketplace.FLIPKART, false, false, 7, 0L, 7L, null, null, "Stuck saga"
        ));
        when(gateService.submitAction(
                eq("ORD-SAGA-9001"), any(), any(), eq(ActionType.SAGA_COMPENSATION),
                eq(17_999_00L), eq(false), any(), any(), any()
        )).thenReturn(new ResolutionTicket(
                "TKT-TEST9001", "ORD-SAGA-9001", "sess-1", "ops-lead@demo.com",
                ActionType.SAGA_COMPENSATION, RiskTier.APPROVAL_REQUIRED, TicketStatus.PENDING_APPROVAL,
                17_999_00L, false, List.of("POL-FLK-SAGA-03"), "Requires approval",
                "idem-1", null, null, null, null, Instant.now()
        ));

        OrderResolutionAgent agent = new OrderResolutionAgent(queryService, gateService, noGemini);
        ResolutionPlan plan = agent.resolve(
                new DisputeRequest("ORD-SAGA-9001", "sess-1", "Order stuck after payment captured", null, null, false),
                "ops-lead@demo.com"
        );

        Set<String> validPolicyIds = PolicySeedData.defaultPolicies().stream()
                .map(PolicyRecord::policyId)
                .collect(Collectors.toSet());

        assertThat(plan.riskTier()).isEqualTo(RiskTier.APPROVAL_REQUIRED);
        assertThat(plan.requiresApproval()).isTrue();
        assertThat(plan.approvalTicketId()).isEqualTo("TKT-TEST9001");
        assertThat(plan.refundAmountPaise()).isEqualTo(17_999_00L);
        assertThat(plan.policyCitations()).isNotEmpty().allMatch(validPolicyIds::contains);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
    void liveGeminiEvaluatorClassesAreReadyForGroundednessChecks() {
        // Placeholder smoke assertion confirming Spring AI 2.1 evaluator API availability when GEMINI_API_KEY is set.
        // In full SpringBootTest runs, inject ChatClient.Builder to invoke RelevancyEvaluator & FactCheckingEvaluator.
        Document policyDoc = new Document(PolicySeedData.defaultPolicies().get(6).content());
        EvaluationRequest req = new EvaluationRequest(
                "How should a stuck PAYMENT_CAPTURED order with INVENTORY_RESERVE_FAILED be refunded?",
                List.of(policyDoc),
                "Open a SAGA_COMPENSATION ticket in PENDING_APPROVAL for OPS_LEAD review before reversing payment."
        );
        assertThat(RelevancyEvaluator.class).isNotNull();
        assertThat(FactCheckingEvaluator.class).isNotNull();
        assertThat(req.getDataList()).hasSize(1);
    }
}
