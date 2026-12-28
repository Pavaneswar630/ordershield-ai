export type UserRole = 'CUSTOMER' | 'SUPPORT_AGENT' | 'OPS_LEAD';
export type Marketplace = 'AMAZON_IN' | 'FLIPKART';
export type RiskTier = 'AUTO_SAFE' | 'APPROVAL_REQUIRED';
export type TicketStatus =
  | 'PENDING_APPROVAL'
  | 'AUTO_EXECUTED'
  | 'APPROVED'
  | 'REJECTED'
  | 'FAILED';

export interface AuthSession {
  token: string;
  userId: string;
  email: string;
  fullName: string;
  role: UserRole;
}

export interface WarmupStatus {
  status: string;
  service: string;
  sagaBroker: string;
  aiMode: string;
  seededOrders: number;
  pendingApprovals: number;
  timestamp: string;
}

export interface OrderItem {
  itemId: string;
  orderId: string;
  sku: string;
  title: string;
  category: string;
  quantity: number;
  unitPricePaise: number;
  lineTotalPaise: number;
  itemStatus: string;
  shipmentGroup: string;
  returnEligible: boolean;
  openBoxVerified: boolean;
  notes: string | null;
}

export interface OrderRecord {
  orderId: string;
  customerId: string;
  marketplace: Marketplace;
  orderStatus: string;
  sagaStatus: string;
  currency: string;
  subtotalPaise: number;
  discountPaise: number;
  shippingPaise: number;
  totalPaise: number;
  refundedPaise: number;
  paymentRef: string | null;
  shipmentTrackingId: string | null;
  splitShipment: boolean;
  openBoxDelivery: boolean;
  promisedDeliveryAt: string | null;
  deliveredAt: string | null;
  returnWindowDays: number;
  placedAt: string;
  updatedAt: string;
  items: OrderItem[];
}

export interface SagaEventRecord {
  eventId: string;
  orderId: string;
  eventType: string;
  sagaStep: string;
  status: string;
  amountPaise: number;
  payloadJson: string;
  errorReason: string | null;
  outboxState: string;
  attempts: number;
  createdAt: string;
}

export interface ResolutionTicket {
  ticketId: string;
  orderId: string;
  sessionId: string | null;
  requestedBy: string;
  actionType: string;
  riskTier: RiskTier;
  status: TicketStatus;
  amountPaise: number;
  returnRequired: boolean;
  policyCitations: string[];
  rationale: string;
  idempotencyKey: string;
  reviewerEmail: string | null;
  reviewerNotes: string | null;
  decidedAt: string | null;
  executedAt: string | null;
  createdAt: string;
}

export interface RefundLedgerEntry {
  ledgerId: string;
  orderId: string;
  ticketId: string | null;
  entryType: string;
  amountPaise: number;
  currency: string;
  idempotencyKey: string;
  executedBy: string;
  notes: string | null;
  createdAt: string;
}

export interface ReturnWindowCheck {
  orderId: string;
  marketplace: Marketplace;
  delivered: boolean;
  withinWindow: boolean;
  returnWindowDays: number;
  daysSinceDelivery: number;
  daysRemaining: number;
  deliveredAt: string | null;
  windowExpiresAt: string | null;
  explanation: string;
}

export interface OrderTimeline {
  order: OrderRecord;
  sagaEvents: SagaEventRecord[];
  tickets: ResolutionTicket[];
  ledgerEntries: RefundLedgerEntry[];
  returnWindow: ReturnWindowCheck;
  generatedAt: string;
}

export interface ResolutionPlan {
  orderId: string;
  disputeType: string;
  recommendedAction: string;
  refundAmountPaise: number;
  refundFormatted: string;
  riskTier: RiskTier;
  requiresApproval: boolean;
  approvalTicketId: string | null;
  policyCitations: string[];
  rationale: string;
  customerMessage: string;
  nextSteps: string[];
  piiRedactionsApplied: number;
  aiEngine: string;
  toolCalls: string[];
}

export interface StreamStageEvent {
  step: string;
  message: string;
}

export function formatPaise(paise: number): string {
  const safe = Math.max(0, Math.round(paise));
  const rupees = Math.floor(safe / 100);
  const rem = safe % 100;
  return `₹${rupees.toLocaleString('en-IN')}.${rem < 10 ? '0' + rem : rem}`;
}
