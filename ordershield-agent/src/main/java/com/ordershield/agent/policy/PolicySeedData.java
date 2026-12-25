package com.ordershield.agent.policy;

import com.ordershield.saga.domain.Marketplace;
import com.ordershield.saga.domain.PolicyRecord;

import java.time.LocalDate;
import java.util.List;

/**
 * Authoritative marketplace policies seeded into both policy_catalog and PgVectorStore.
 */
public final class PolicySeedData {

    private PolicySeedData() {
    }

    public static List<PolicyRecord> defaultPolicies() {
        LocalDate from = LocalDate.of(2025, 1, 1);
        LocalDate until = LocalDate.of(2028, 12, 31);

        return List.of(
                new PolicyRecord(
                        "POL-AMZ-OBD-01",
                        Marketplace.AMAZON_IN,
                        "ELECTRONICS",
                        "Amazon.in Open-Box Electronics Mismatch Policy",
                        "For electronics delivered with open-box delivery (OBD), customers must report item mismatch, missing accessories, or physical damage within 48 hours of OTP confirmation. Verified mismatches qualify for full replacement or refund. Refunds above ₹5,000 require OPS_LEAD approval ticket before settlement.",
                        "2.1",
                        from, until
                ),
                new PolicyRecord(
                        "POL-AMZ-RET-02",
                        Marketplace.AMAZON_IN,
                        "APPAREL",
                        "Amazon.in Apparel & Footwear 10-Day Return Policy",
                        "Apparel and footwear items may be returned within 10 calendar days of delivery if unworn with original tags and packaging. Standard return-backed refunds up to ₹5,000 are AUTO_SAFE and settled automatically once pickup is scheduled.",
                        "1.4",
                        from, until
                ),
                new PolicyRecord(
                        "POL-AMZ-SLA-03",
                        Marketplace.AMAZON_IN,
                        "GENERAL",
                        "Amazon.in Split-Shipment SLA Breach Remedy",
                        "When a split-shipment order breaches the promised delivery SLA by more than 48 hours on any pending parcel, customers are eligible for a ₹250 goodwill SLA credit (AUTO_SAFE) or free cancellation with full refund for the delayed shipment leg.",
                        "1.2",
                        from, until
                ),
                new PolicyRecord(
                        "POL-AMZ-TIER-04",
                        Marketplace.AMAZON_IN,
                        "GENERAL",
                        "OrderShield Risk-Tier Refund & No-Return Approval Gate",
                        "AUTO_SAFE refunds apply only to standard return-backed refunds less than or equal to ₹5,000 (500,000 paise). Any refund exceeding ₹5,000, any refund issued without physical return (no-return refund), or any stuck saga payment reversal is strictly APPROVAL_REQUIRED and must be routed to the OPS_LEAD approval queue.",
                        "3.0",
                        from, until
                ),
                new PolicyRecord(
                        "POL-FLK-OBD-01",
                        Marketplace.FLIPKART,
                        "ELECTRONICS",
                        "Flipkart Open-Box Delivery & Dead-on-Arrival Policy",
                        "Flipkart high-value electronics carry a 7-day service-center replacement window. If an open-box inspection fails or serial number mismatches the invoice, support must log the discrepancy and escalate refunds over ₹5,000 for OPS_LEAD sign-off.",
                        "2.0",
                        from, until
                ),
                new PolicyRecord(
                        "POL-FLK-HOME-02",
                        Marketplace.FLIPKART,
                        "HOME_APPLIANCE",
                        "Flipkart Large Appliance Transit Damage Policy",
                        "Large appliances arriving with visible transit denting or broken screen must be photographed within 24 hours. No-return partial or full refunds for damaged large items require OPS_LEAD approval to prevent inventory fraud.",
                        "1.5",
                        from, until
                ),
                new PolicyRecord(
                        "POL-FLK-SAGA-03",
                        Marketplace.FLIPKART,
                        "GENERAL",
                        "OrderShield Stuck Saga Compensation Playbook",
                        "Orders stuck in PAYMENT_CAPTURED with INVENTORY_RESERVE_FAILED must never be refunded autonomously by agents. Open a SAGA_COMPENSATION ticket in PENDING_APPROVAL so OPS_LEAD verifies payment gateway state and approves idempotent payment reversal.",
                        "1.8",
                        from, until
                )
        );
    }
}
