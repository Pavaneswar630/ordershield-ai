package com.ordershield.agent.advisor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pre-advisor that masks customer PII (emails, phone numbers, Aadhaar, PAN, UPI IDs, card numbers)
 * BEFORE the prompt leaves the JVM toward Gemini or session storage.
 */
public class PiiMaskingAdvisor implements CallAdvisor, StreamAdvisor {

    public static final String PII_REDACTION_COUNT_KEY = "ordershield.pii.redactions";
    private static final Logger log = LoggerFactory.getLogger(PiiMaskingAdvisor.class);

    @Override
    public String getName() {
        return "PiiMaskingAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientRequest masked = sanitizeRequest(request);
        return chain.nextCall(masked);
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        ChatClientRequest masked = sanitizeRequest(request);
        return chain.nextStream(masked);
    }

    private ChatClientRequest sanitizeRequest(ChatClientRequest request) {
        List<Message> originalMessages = request.prompt().getInstructions();
        List<Message> sanitized = new ArrayList<>(originalMessages.size());
        int totalRedactions = 0;

        for (Message msg : originalMessages) {
            if (msg instanceof UserMessage userMessage) {
                PiiMasker.RedactionResult res = PiiMasker.mask(userMessage.getText());
                totalRedactions += res.redactionCount();
                sanitized.add(new UserMessage(res.maskedText()));
            } else {
                sanitized.add(msg);
            }
        }

        Map<String, Object> nextContext = new HashMap<>(request.context());
        nextContext.put(PII_REDACTION_COUNT_KEY, totalRedactions);

        if (totalRedactions > 0) {
            log.info("PiiMaskingAdvisor redacted {} sensitive token(s) prior to model invocation", totalRedactions);
        }

        Prompt nextPrompt = new Prompt(sanitized, request.prompt().getOptions());
        return request.mutate()
                .prompt(nextPrompt)
                .context(nextContext)
                .build();
    }
}
