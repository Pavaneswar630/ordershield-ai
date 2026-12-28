package com.ordershield.api.seed;

import com.ordershield.agent.policy.PolicySeedData;
import com.ordershield.saga.domain.PolicyRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Idempotent startup seeder using INSERT ... ON CONFLICT DO NOTHING.
 * Seeds:
 *   - limited customer/support demo users and an optional explicitly configured OPS_LEAD
 *   - 10 realistic marketplace orders (electronics open-box mismatch, split-shipment SLA breach,
 *     apparel return, high-value refund, expired window, transit damage, etc.)
 *   - 1 stuck saga order (ORD-SAGA-9001: PAYMENT_CAPTURED with INVENTORY_RESERVE_FAILED)
 *   - 7 return/open-box/SLA/risk-tier policy chunks embedded into pgvector (when VectorStore is active)
 */
@Component
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final VectorStore vectorStore;
    private final String opsLeadEmail;
    private final String opsLeadPassword;

    public DemoDataSeeder(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            ObjectProvider<VectorStore> vectorStoreProvider,
            @Value("${app.seed.ops-lead-email:}") String opsLeadEmail,
            @Value("${app.seed.ops-lead-password:}") String opsLeadPassword) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.vectorStore = vectorStoreProvider.getIfAvailable();
        this.opsLeadEmail = opsLeadEmail;
        this.opsLeadPassword = opsLeadPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedUsers();
        seedOrdersAndItems();
        seedSagaEvents();
        seedInitialPendingTicket();
        seedPolicies();
        log.info("OrderShield AI idempotent seed completed.");
    }

    private void seedUsers() {
        String demoHash = passwordEncoder.encode("demo1234");
        seedUser("usr-cust-1", "customer@demo.com", demoHash, "Aarav Sharma", "CUSTOMER");
        seedUser("usr-agent-1", "agent@demo.com", demoHash, "Neha Verma", "SUPPORT_AGENT");
        if (opsLeadEmail.isBlank() && opsLeadPassword.isBlank()) {
            jdbcTemplate.update(
                    "DELETE FROM users WHERE role = 'OPS_LEAD' AND (email = 'ops-lead@demo.com' OR id = 'usr-ops-configured')");
            return;
        }
        if (opsLeadEmail.isBlank() || opsLeadPassword.length() < 12) {
            throw new IllegalStateException(
                    "Configure both ORDERSHIELD_OPS_LEAD_EMAIL and an ORDERSHIELD_OPS_LEAD_PASSWORD of at least 12 characters.");
        }
        String normalizedOpsLeadEmail = opsLeadEmail.trim().toLowerCase(java.util.Locale.ROOT);
        if (!normalizedOpsLeadEmail.contains("@")
                || normalizedOpsLeadEmail.equals("customer@demo.com")
                || normalizedOpsLeadEmail.equals("agent@demo.com")) {
            throw new IllegalStateException("Configure a valid OPS_LEAD email distinct from the demo customer and support accounts.");
        }
        jdbcTemplate.update(
                "DELETE FROM users WHERE id = 'usr-ops-configured' AND email <> ? AND role = 'OPS_LEAD'",
                normalizedOpsLeadEmail
        );
        if (!"ops-lead@demo.com".equalsIgnoreCase(opsLeadEmail.trim())) {
            jdbcTemplate.update("DELETE FROM users WHERE email = 'ops-lead@demo.com' AND role = 'OPS_LEAD'");
        }
        jdbcTemplate.update(
                """
                INSERT INTO users (id, email, password_hash, full_name, role)
                VALUES ('usr-ops-configured', ?, ?, 'Operations Lead', 'OPS_LEAD')
                ON CONFLICT (email) DO UPDATE
                SET password_hash = EXCLUDED.password_hash, full_name = EXCLUDED.full_name, role = EXCLUDED.role
                """,
                normalizedOpsLeadEmail,
                passwordEncoder.encode(opsLeadPassword)
        );
    }

    private void seedUser(String id, String email, String hash, String name, String role) {
        jdbcTemplate.update(
                """
                INSERT INTO users (id, email, password_hash, full_name, role)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (email) DO NOTHING
                """,
                id, email, hash, name, role
        );
    }

    private void seedOrdersAndItems() {
        Instant now = Instant.now();

        // 1. Electronics open-box mismatch (high value > ₹5,000 -> APPROVAL_REQUIRED)
        seedOrder("ORD-AMZ-1001", "usr-cust-1", "AMAZON_IN", "DISPUTED", "COMPLETED",
                124_999_00L, 5_000_00L, 0L, 119_999_00L, 0L, "PAY-AMZ-88101", "AWB-DEL-1001",
                false, true, now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(1)), 7, now.minus(Duration.ofDays(5)));
        seedItem("ITM-1001-1", "ORD-AMZ-1001", "SKU-MAC-M4", "MacBook Air M4 16GB/256GB (Starlight)",
                "ELECTRONICS", 1, 124_999_00L, 124_999_00L, "OPEN_BOX_MISMATCH", "SHIPMENT_1", true, false,
                "Customer reported silver chassis delivered instead of Starlight; serial mismatch noted on OBD slip.");

        // 2. Apparel return within window (<= ₹5,000 -> AUTO_SAFE)
        seedOrder("ORD-AMZ-1002", "usr-cust-1", "AMAZON_IN", "DELIVERED", "COMPLETED",
                2_499_00L, 200_00L, 0L, 2_299_00L, 0L, "PAY-AMZ-88102", "AWB-DEL-1002",
                false, false, now.minus(Duration.ofDays(4)), now.minus(Duration.ofDays(3)), 10, now.minus(Duration.ofDays(7)));
        seedItem("ITM-1002-1", "ORD-AMZ-1002", "SKU-JKT-L", "Men's Weatherproof Running Jacket (Size L)",
                "APPAREL", 1, 2_499_00L, 2_499_00L, "DELIVERED", "SHIPMENT_1", true, false,
                "Unworn, original tags intact. Customer wants size refund.");

        // 3. Split-shipment SLA breach (one leg delivered, second leg delayed > 48h)
        seedOrder("ORD-AMZ-1003", "usr-cust-1", "AMAZON_IN", "PARTIALLY_DELIVERED", "SHIPMENT_CREATED",
                4_798_00L, 0L, 0L, 4_798_00L, 0L, "PAY-AMZ-88103", "AWB-SPLIT-1003",
                true, false, now.minus(Duration.ofDays(3)), now.minus(Duration.ofDays(3)), 7, now.minus(Duration.ofDays(8)));
        seedItem("ITM-1003-1", "ORD-AMZ-1003", "SKU-KB-MECH", "Wireless Mechanical Keyboard",
                "ELECTRONICS", 1, 3_499_00L, 3_499_00L, "DELIVERED", "SHIPMENT_1", true, false, "Delivered on schedule.");
        seedItem("ITM-1003-2", "ORD-AMZ-1003", "SKU-MOUSE-PAD", "Desk Mat XL Felt Edition",
                "GENERAL", 1, 1_299_00L, 1_299_00L, "IN_TRANSIT_DELAYED", "SHIPMENT_2", true, false, "Breached SLA by 72+ hours.");

        // 4. Low-value electronics accessory defect (AUTO_SAFE eligible)
        seedOrder("ORD-AMZ-1004", "usr-cust-1", "AMAZON_IN", "DELIVERED", "COMPLETED",
                1_899_00L, 100_00L, 0L, 1_799_00L, 0L, "PAY-AMZ-88104", "AWB-DEL-1004",
                false, false, now.minus(Duration.ofDays(3)), now.minus(Duration.ofDays(2)), 7, now.minus(Duration.ofDays(6)));
        seedItem("ITM-1004-1", "ORD-AMZ-1004", "SKU-GAN-65W", "65W GaN USB-C Fast Charger",
                "ELECTRONICS", 1, 1_899_00L, 1_899_00L, "DELIVERED", "SHIPMENT_1", true, false, "Charging port intermittent.");

        // 5. Expired return window (delivered 24 days ago, 7-day window)
        seedOrder("ORD-AMZ-1005", "usr-cust-1", "AMAZON_IN", "DELIVERED", "COMPLETED",
                3_299_00L, 0L, 0L, 3_299_00L, 0L, "PAY-AMZ-88105", "AWB-DEL-1005",
                false, false, now.minus(Duration.ofDays(25)), now.minus(Duration.ofDays(24)), 7, now.minus(Duration.ofDays(28)));
        seedItem("ITM-1005-1", "ORD-AMZ-1005", "SKU-EAR-TWS", "Noise-Cancelling Earbuds Gen 2",
                "ELECTRONICS", 1, 3_299_00L, 3_299_00L, "DELIVERED", "SHIPMENT_1", false, false, "Outside 7-day return window.");

        // 6. Flipkart open-box phone camera defect (> ₹5,000)
        seedOrder("ORD-FLK-2001", "usr-cust-1", "FLIPKART", "DISPUTED", "COMPLETED",
                34_999_00L, 2_000_00L, 0L, 32_999_00L, 0L, "PAY-FLK-99201", "EKART-2001",
                false, true, now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(1)), 7, now.minus(Duration.ofDays(4)));
        seedItem("ITM-2001-1", "ORD-FLK-2001", "SKU-PHN-PRO", "OnePlus Nord Pro 5G (12GB/256GB)",
                "ELECTRONICS", 1, 34_999_00L, 34_999_00L, "DOA_REPORTED", "SHIPMENT_1", true, true,
                "Rear camera module dead on arrival during OBD setup check.");

        // 7. Flipkart large appliance transit damage (no-return candidate -> APPROVAL_REQUIRED)
        seedOrder("ORD-FLK-2002", "usr-cust-1", "FLIPKART", "DISPUTED", "COMPLETED",
                28_999_00L, 1_500_00L, 499_00L, 27_998_00L, 0L, "PAY-FLK-99202", "EKART-2002",
                false, true, now.minus(Duration.ofDays(1)), now.minus(Duration.ofDays(1)), 7, now.minus(Duration.ofDays(6)));
        seedItem("ITM-2002-1", "ORD-FLK-2002", "SKU-TV-55-4K", "55-inch 4K QLED Smart TV",
                "HOME_APPLIANCE", 1, 28_999_00L, 28_999_00L, "TRANSIT_DAMAGED", "SHIPMENT_1", true, false,
                "Upper-right bezel cracked inside shipping crate; customer uploaded unboxing photos.");

        // 8. Flipkart apparel bundle return (<= ₹5,000)
        seedOrder("ORD-FLK-2003", "usr-cust-1", "FLIPKART", "DELIVERED", "COMPLETED",
                3_798_00L, 300_00L, 0L, 3_498_00L, 0L, "PAY-FLK-99203", "EKART-2003",
                false, false, now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(2)), 10, now.minus(Duration.ofDays(5)));
        seedItem("ITM-2003-1", "ORD-FLK-2003", "SKU-SHOE-RUN", "Cushioned Marathon Trainers (UK 9)",
                "APPAREL", 1, 2_599_00L, 2_599_00L, "DELIVERED", "SHIPMENT_1", true, false, "Sizing runs narrow.");
        seedItem("ITM-2003-2", "ORD-FLK-2003", "SKU-SOCK-3PK", "Merino Running Socks (3-Pack)",
                "APPAREL", 1, 1_199_00L, 1_199_00L, "DELIVERED", "SHIPMENT_1", true, false, "Unopened pack.");

        // 9. Flipkart partially refunded order
        seedOrder("ORD-FLK-2004", "usr-cust-1", "FLIPKART", "PARTIALLY_REFUNDED", "COMPLETED",
                4_500_00L, 0L, 0L, 4_500_00L, 500_00L, "PAY-FLK-99204", "EKART-2004",
                true, false, now.minus(Duration.ofDays(3)), now.minus(Duration.ofDays(3)), 7, now.minus(Duration.ofDays(9)));
        seedItem("ITM-2004-1", "ORD-FLK-2004", "SKU-BLENDER-PRO", "Nutri Blender 1000W",
                "HOME_APPLIANCE", 1, 4_500_00L, 4_500_00L, "DELIVERED", "SHIPMENT_1", true, false, "₹500 cosmetic credit already issued.");

        // 10. STUCK SAGA ORDER: PAYMENT_CAPTURED + INVENTORY_RESERVE_FAILED
        seedOrder("ORD-SAGA-9001", "usr-cust-1", "FLIPKART", "STUCK_SAGA", "INVENTORY_RESERVE_FAILED",
                18_999_00L, 1_000_00L, 0L, 17_999_00L, 0L, "PAY-FLK-STUCK-9001", null,
                false, true, now.plus(Duration.ofDays(2)), null, 7, now.minus(Duration.ofHours(14)));
        seedItem("ITM-9001-1", "ORD-SAGA-9001", "SKU-MON-27QHD", "27-inch 165Hz QHD Gaming Monitor",
                "ELECTRONICS", 1, 18_999_00L, 18_999_00L, "OUT_OF_STOCK_AFTER_PAYMENT", "SHIPMENT_1", false, false,
                "Payment captured on Razorpay/UPI gateway, but warehouse BLR-FC2 reservation failed due to oversell race.");
    }

    private void seedOrder(
            String orderId, String customerId, String marketplace, String orderStatus, String sagaStatus,
            long subtotal, long discount, long shipping, long total, long refunded,
            String paymentRef, String trackingId, boolean split, boolean openBox,
            Instant promised, Instant delivered, int returnDays, Instant placed) {
        jdbcTemplate.update(
                """
                INSERT INTO orders (
                    order_id, customer_id, marketplace, order_status, saga_status, currency,
                    subtotal_paise, discount_paise, shipping_paise, total_paise, refunded_paise,
                    payment_ref, shipment_tracking_id, split_shipment, open_box_delivery,
                    promised_delivery_at, delivered_at, return_window_days, placed_at
                ) VALUES (?, ?, ?, ?, ?, 'INR', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (order_id) DO NOTHING
                """,
                orderId, customerId, marketplace, orderStatus, sagaStatus,
                subtotal, discount, shipping, total, refunded,
                paymentRef, trackingId, split, openBox,
                ts(promised), ts(delivered), returnDays, ts(placed)
        );
    }

    private void seedItem(
            String itemId, String orderId, String sku, String title, String category,
            int qty, long unitPaise, long linePaise, String status, String group,
            boolean returnEligible, boolean obdVerified, String notes) {
        jdbcTemplate.update(
                """
                INSERT INTO order_items (
                    item_id, order_id, sku, title, category, quantity, unit_price_paise, line_total_paise,
                    item_status, shipment_group, return_eligible, open_box_verified, notes
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (item_id) DO NOTHING
                """,
                itemId, orderId, sku, title, category, qty, unitPaise, linePaise,
                status, group, returnEligible, obdVerified, notes
        );
    }

    private void seedSagaEvents() {
        Instant now = Instant.now();
        // Normal completed saga sample
        seedEvent("EVT-1001-1", "ORD-AMZ-1001", "ORDER_PLACED", "ORDER_CREATE", "SUCCEEDED", 119_999_00L, null, now.minus(Duration.ofDays(5)));
        seedEvent("EVT-1001-2", "ORD-AMZ-1001", "PAYMENT_CAPTURED", "PAYMENT_AUTH", "SUCCEEDED", 119_999_00L, null, now.minus(Duration.ofDays(5)).plusSeconds(12));
        seedEvent("EVT-1001-3", "ORD-AMZ-1001", "INVENTORY_RESERVED", "INVENTORY_LOCK", "SUCCEEDED", 0L, null, now.minus(Duration.ofDays(5)).plusSeconds(25));
        seedEvent("EVT-1001-4", "ORD-AMZ-1001", "OPEN_BOX_MISMATCH_REPORTED", "DELIVERY_VERIFY", "DISPUTED", 119_999_00L, "Serial number mismatch on MacBook Air OBD slip", now.minus(Duration.ofDays(1)));

        // Split-shipment SLA breach events
        seedEvent("EVT-1003-1", "ORD-AMZ-1003", "PAYMENT_CAPTURED", "PAYMENT_AUTH", "SUCCEEDED", 4_798_00L, null, now.minus(Duration.ofDays(8)));
        seedEvent("EVT-1003-2", "ORD-AMZ-1003", "SHIPMENT_1_DELIVERED", "FULFILLMENT", "SUCCEEDED", 3_499_00L, null, now.minus(Duration.ofDays(3)));
        seedEvent("EVT-1003-3", "ORD-AMZ-1003", "SHIPMENT_2_SLA_BREACHED", "CARRIER_TRACK", "DELAYED", 1_299_00L, "Delayed >72h at HYD sort hub", now.minus(Duration.ofHours(10)));

        // Stuck Saga events for ORD-SAGA-9001
        seedEvent("EVT-9001-1", "ORD-SAGA-9001", "ORDER_PLACED", "ORDER_CREATE", "SUCCEEDED", 17_999_00L, null, now.minus(Duration.ofHours(14)));
        seedEvent("EVT-9001-2", "ORD-SAGA-9001", "PAYMENT_CAPTURED", "PAYMENT_AUTH", "SUCCEEDED", 17_999_00L, null, now.minus(Duration.ofHours(14)).plusSeconds(9));
        seedEvent("EVT-9001-3", "ORD-SAGA-9001", "INVENTORY_RESERVE_FAILED", "INVENTORY_LOCK", "FAILED", 17_999_00L,
                "WAREHOUSE_BLR_FC2 returned OUT_OF_STOCK (concurrent flash-sale oversell); compensation pending OPS_LEAD approval.",
                now.minus(Duration.ofHours(14)).plusSeconds(22));
    }

    private void seedEvent(String id, String orderId, String type, String step, String status, long amount, String error, Instant created) {
        jdbcTemplate.update(
                """
                INSERT INTO saga_events (
                    event_id, order_id, event_type, saga_step, status, amount_paise,
                    payload_json, error_reason, outbox_state, attempts, published_at, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, '{}', ?, 'PUBLISHED', 1, ?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """,
                id, orderId, type, step, status, amount, error, ts(created), ts(created)
        );
    }

    private void seedInitialPendingTicket() {
        jdbcTemplate.update(
                """
                INSERT INTO resolution_tickets (
                    ticket_id, order_id, session_id, requested_by, action_type, risk_tier,
                    status, amount_paise, return_required, policy_citations_json, rationale,
                    idempotency_key
                ) VALUES (
                    'TKT-SAGA9001', 'ORD-SAGA-9001', 'seed-saga-monitor', 'agent@demo.com',
                    'SAGA_COMPENSATION', 'APPROVAL_REQUIRED', 'PENDING_APPROVAL',
                    1799900, FALSE, '["POL-FLK-SAGA-03"]',
                    'Detected stuck saga: PAYMENT_CAPTURED (PAY-FLK-STUCK-9001) followed by INVENTORY_RESERVE_FAILED. Awaiting OPS_LEAD sign-off to reverse ₹17,999.00.',
                    'seed:saga-comp:ORD-SAGA-9001'
                )
                ON CONFLICT (ticket_id) DO NOTHING
                """
        );
    }

    private void seedPolicies() {
        List<PolicyRecord> policies = PolicySeedData.defaultPolicies();
        for (PolicyRecord p : policies) {
            jdbcTemplate.update(
                    """
                    INSERT INTO policy_catalog (
                        policy_id, marketplace, category, title, content, version,
                        effective_from, effective_until, effective_from_epoch, effective_until_epoch
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (policy_id) DO NOTHING
                    """,
                    p.policyId(), p.marketplace().name(), p.category(), p.title(), p.content(), p.version(),
                    p.effectiveFrom(), p.effectiveUntil(), p.effectiveFrom().toEpochDay(), p.effectiveUntil().toEpochDay()
            );
        }

        if (vectorStore == null) {
            log.info("VectorStore bean not active (no GEMINI_API_KEY configured); policy_catalog seeded cleanly without embeddings.");
            return;
        }

        Integer existingVectors = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM policy_documents", Integer.class);
        if (existingVectors != null && existingVectors > 0) {
            log.info("pgvector policy_documents already contains {} chunk(s); skipping re-embedding.", existingVectors);
            return;
        }

        try {
            List<Document> docs = policies.stream()
                    .map(p -> new Document(
                            p.title() + "\n" + p.content(),
                            Map.of(
                                    "policy_id", p.policyId(),
                                    "marketplace", p.marketplace().name(),
                                    "category", p.category(),
                                    "title", p.title(),
                                    "version", p.version(),
                                    "effective_from_epoch", p.effectiveFrom().toEpochDay(),
                                    "effective_until_epoch", p.effectiveUntil().toEpochDay()
                            )
                    ))
                    .toList();
            vectorStore.add(docs);
            log.info("Embedded and stored {} policy chunks into pgvector table policy_documents.", docs.size());
        } catch (Exception ex) {
            log.warn("Could not embed policies into pgvector at startup (check GEMINI_API_KEY / Neon vector extension): {}",
                    ex.getMessage());
        }
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
