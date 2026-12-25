package com.ordershield.agent.advisor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.core.Ordered;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Policy RAG advisor backed by PgVectorStore with strict metadata filtering on
 * marketplace, category, and effective date window so stale or cross-marketplace policies never leak.
 */
public class PolicyRagAdvisor implements CallAdvisor {

    public static final String CTX_MARKETPLACE = "ordershield.rag.marketplace";
    public static final String CTX_CATEGORY = "ordershield.rag.category";
    public static final String CTX_AS_OF_EPOCH_DAY = "ordershield.rag.asOfEpochDay";
    public static final String CTX_RETRIEVED_POLICIES = "ordershield.rag.retrievedPolicyIds";

    private static final Logger log = LoggerFactory.getLogger(PolicyRagAdvisor.class);

    private final VectorStore vectorStore;
    private final int topK;

    public PolicyRagAdvisor(VectorStore vectorStore, int topK) {
        this.vectorStore = vectorStore;
        this.topK = topK;
    }

    @Override
    public String getName() {
        return "PolicyRagAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 50;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        if (vectorStore == null) {
            return chain.nextCall(request);
        }

        Map<String, Object> ctx = request.context();
        String marketplace = String.valueOf(ctx.getOrDefault(CTX_MARKETPLACE, "AMAZON_IN"));
        String category = String.valueOf(ctx.getOrDefault(CTX_CATEGORY, "GENERAL"));
        long asOfEpochDay = ctx.containsKey(CTX_AS_OF_EPOCH_DAY)
                ? ((Number) ctx.get(CTX_AS_OF_EPOCH_DAY)).longValue()
                : LocalDate.now().toEpochDay();

        String queryText = extractUserQuery(request.prompt());
        Filter.Expression filter = buildPolicyFilter(marketplace, category, asOfEpochDay);

        List<Document> docs;
        try {
            SearchRequest searchRequest = SearchRequest.builder()
                    .query(queryText)
                    .topK(topK)
                    .similarityThreshold(0.45)
                    .filterExpression(filter)
                    .build();
            docs = vectorStore.similaritySearch(searchRequest);
        } catch (Exception ex) {
            log.warn("PgVectorStore policy search failed (continuing without RAG context): {}", ex.getMessage());
            docs = List.of();
        }

        List<String> policyIds = docs.stream()
                .map(d -> String.valueOf(d.getMetadata().getOrDefault("policy_id", "UNKNOWN")))
                .distinct()
                .toList();

        Map<String, Object> nextContext = new HashMap<>(ctx);
        nextContext.put(CTX_RETRIEVED_POLICIES, policyIds);

        if (docs.isEmpty()) {
            return chain.nextCall(request.mutate().context(nextContext).build());
        }

        String policyBlock = docs.stream()
                .map(d -> {
                    Map<String, Object> m = d.getMetadata();
                    return String.format("[%s | v%s | %s | %s]\n%s",
                            m.getOrDefault("policy_id", "POLICY"),
                            m.getOrDefault("version", "1.0"),
                            m.getOrDefault("marketplace", marketplace),
                            m.getOrDefault("title", "Marketplace Policy"),
                            d.getText());
                })
                .collect(Collectors.joining("\n---\n"));

        List<Message> messages = new ArrayList<>(request.prompt().getInstructions());
        messages.add(new SystemMessage(
                """
                Authoritative active marketplace policies (cite exact policy IDs like POL-AMZ-OBD-01; do NOT invent policy rules):
                %s
                """.formatted(policyBlock)));

        Prompt nextPrompt = new Prompt(messages, request.prompt().getOptions());
        return chain.nextCall(request.mutate().prompt(nextPrompt).context(nextContext).build());
    }

    public static Filter.Expression buildPolicyFilter(String marketplace, String category, long asOfEpochDay) {
        FilterExpressionBuilder b = new FilterExpressionBuilder();
        var categoryFilter = "GENERAL".equalsIgnoreCase(category)
                ? b.eq("category", "GENERAL")
                : b.or(b.eq("category", category.toUpperCase()), b.eq("category", "GENERAL"));

        return b.and(
                b.and(b.eq("marketplace", marketplace.toUpperCase()), categoryFilter),
                b.and(
                        b.lte("effective_from_epoch", asOfEpochDay),
                        b.gte("effective_until_epoch", asOfEpochDay)
                )
        ).build();
    }

    private String extractUserQuery(Prompt prompt) {
        return prompt.getUserMessage() != null ? prompt.getUserMessage().getText() : prompt.getContents();
    }
}
