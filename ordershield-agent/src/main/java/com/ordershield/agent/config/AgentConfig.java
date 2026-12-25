package com.ordershield.agent.config;

import com.ordershield.agent.advisor.PiiMaskingAdvisor;
import com.ordershield.agent.advisor.PolicyRagAdvisor;
import com.ordershield.agent.tools.OrderResolutionTools;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * Configures Spring AI 2.1 ChatClient with:
 *   1. PiiMaskingAdvisor (pre-advisor before Gemini/session)
 *   2. SessionAdvisors (JDBC event-sourced persistence)
 *   3. PolicyRagAdvisor (PgVectorStore filtered by marketplace/category/effective date)
 *   4. OrderResolutionTools (risk-tiered @Tool execution)
 */
@Configuration
@ConditionalOnExpression("T(org.springframework.util.StringUtils).hasText('${GEMINI_API_KEY:}')")
public class AgentConfig {

    public static final String SYSTEM_PROMPT = """
            You are OrderShield AI, a policy-grounded marketplace order resolution agent for Amazon.in and Flipkart orders.
            Rules:
            1. Always inspect the order timeline and return window using your tools before recommending any refund or compensation.
            2. Compute and pass ALL monetary amounts strictly as INTEGER PAISE (1 INR = 100 paise). Never invent prices or float values.
            3. Cite exact active policy IDs retrieved in context (e.g., POL-AMZ-OBD-01, POL-FLK-SAGA-03). Never fabricate policy terms.
            4. Human-in-the-loop gate:
               - Standard return-backed refunds <= ₹5,000 (500000 paise) use initiateStandardRefund (AUTO_SAFE).
               - Refunds > ₹5,000 use initiateStandardRefund (automatically escalated to PENDING_APPROVAL).
               - No-return refunds ALWAYS use requestNoReturnRefund (APPROVAL_REQUIRED).
               - Stuck saga orders (PAYMENT_CAPTURED + INVENTORY_RESERVE_FAILED) ALWAYS use requestStuckSagaCompensation (APPROVAL_REQUIRED).
            5. Return a concise, structured ResolutionPlan JSON matching the required schema.
            """;

    @Bean
    public PiiMaskingAdvisor piiMaskingAdvisor() {
        return new PiiMaskingAdvisor();
    }

    @Bean
    public PolicyRagAdvisor policyRagAdvisor(ObjectProvider<VectorStore> vectorStoreProvider) {
        return new PolicyRagAdvisor(vectorStoreProvider.getIfAvailable(), 4);
    }

    @Bean
    @ConditionalOnBean(ChatModel.class)
    public ChatClient orderShieldChatClient(
            ChatModel chatModel,
            PiiMaskingAdvisor piiMaskingAdvisor,
            PolicyRagAdvisor policyRagAdvisor,
            ObjectProvider<SessionService> sessionServiceProvider,
            OrderResolutionTools resolutionTools) {

        List<Advisor> advisors = new ArrayList<>();
        advisors.add(piiMaskingAdvisor);

        SessionService sessionService = sessionServiceProvider.getIfAvailable();
        if (sessionService != null) {
            List<Advisor> sessionAdvisors = SessionAdvisors.builder(sessionService).build();
            advisors.addAll(sessionAdvisors);
        }
        advisors.add(policyRagAdvisor);

        return ChatClient.builder(chatModel)
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(advisors)
                .defaultTools(resolutionTools)
                .build();
    }
}