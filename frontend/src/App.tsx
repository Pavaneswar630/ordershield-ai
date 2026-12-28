import { useCallback, useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { api } from './api';
import type {
  AuthSession,
  OrderRecord,
  OrderTimeline,
  ResolutionPlan,
  ResolutionTicket,
  StreamStageEvent,
  WarmupStatus,
} from './types';
import { formatPaise } from './types';

type TabKey = 'chat' | 'orders' | 'approvals';

const DEMO_ACCOUNTS = [
  { email: 'agent@demo.com', label: 'Support Agent', role: 'SUPPORT_AGENT' },
  { email: 'customer@demo.com', label: 'Customer', role: 'CUSTOMER' },
];

export default function App() {
  const [tab, setTab] = useState<TabKey>('chat');
  const [warmup, setWarmup] = useState<WarmupStatus | null>(null);
  const [warmupError, setWarmupError] = useState<string | null>(null);
  const [session, setSession] = useState<AuthSession | null>(null);
  const [accountLoginOpen, setAccountLoginOpen] = useState(false);
  const [accountEmail, setAccountEmail] = useState('');
  const [accountPassword, setAccountPassword] = useState('');
  const [accountLoginBusy, setAccountLoginBusy] = useState(false);
  const [orders, setOrders] = useState<OrderRecord[]>([]);
  const [selectedOrderId, setSelectedOrderId] = useState<string>('ORD-SAGA-9001');
  const [timeline, setTimeline] = useState<OrderTimeline | null>(null);
  const [tickets, setTickets] = useState<ResolutionTicket[]>([]);
  const [globalError, setGlobalError] = useState<string | null>(null);

  // Chat state
  const [chatMessage, setChatMessage] = useState(
    'My monitor order is stuck after payment capture (contact +91 9876543210 or aarav@example.com). Please recover this saga safely.',
  );
  const [noReturnRequested, setNoReturnRequested] = useState(false);
  const [sessionId] = useState(() => `ui-${Math.random().toString(36).slice(2, 10)}`);
  const [stages, setStages] = useState<StreamStageEvent[]>([]);
  const [plan, setPlan] = useState<ResolutionPlan | null>(null);
  const [resolving, setResolving] = useState(false);

  // Approval notes per ticket
  const [reviewNotes, setReviewNotes] = useState<Record<string, string>>({});
  const [decidingId, setDecidingId] = useState<string | null>(null);

  const loadData = useCallback(async (auth: AuthSession) => {
    try {
      setGlobalError(null);
      const orderList = await api.listOrders(auth.token);
      setOrders(orderList);
      if (orderList.length > 0 && !orderList.some((o) => o.orderId === selectedOrderId)) {
        setSelectedOrderId(orderList[0].orderId);
      }
      if (auth.role === 'SUPPORT_AGENT' || auth.role === 'OPS_LEAD') {
        const queue = await api.listApprovals(auth.token);
        setTickets(queue);
      } else {
        setTickets([]);
      }
    } catch (err) {
      setGlobalError(err instanceof Error ? err.message : 'Failed loading data');
    }
  }, [selectedOrderId]);

  const switchDemoRole = useCallback(async (email: string) => {
    try {
      setGlobalError(null);
      const auth = await api.login(email, 'demo1234');
      setSession(auth);
      await loadData(auth);
    } catch (err) {
      setGlobalError(err instanceof Error ? err.message : 'Login failed');
    }
  }, [loadData]);

  async function handleAccountLogin(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setAccountLoginBusy(true);
    setGlobalError(null);
    try {
      const auth = await api.login(accountEmail, accountPassword);
      setSession(auth);
      setAccountPassword('');
      setAccountLoginOpen(false);
      await loadData(auth);
    } catch (err) {
      setGlobalError(err instanceof Error ? err.message : 'Login failed');
    } finally {
      setAccountLoginBusy(false);
    }
  }

  // Initial cold-start warmup probe + least-privilege demo sign-in.
  useEffect(() => {
    let active = true;
    api.warmup()
      .then((status) => {
        if (!active) return;
        setWarmup(status);
        setWarmupError(null);
        return switchDemoRole('customer@demo.com');
      })
      .catch((err) => {
        if (!active) return;
        setWarmupError(
          err instanceof Error
            ? `Backend unreachable (Render container may be waking up): ${err.message}`
            : 'Backend is still starting up...',
        );
      });
    return () => {
      active = false;
    };
  }, [switchDemoRole]);

  // Load order timeline whenever selected order changes
  useEffect(() => {
    if (!session || !selectedOrderId) return;
    api.getTimeline(session.token, selectedOrderId)
      .then(setTimeline)
      .catch(() => setTimeline(null));
  }, [session, selectedOrderId]);

  const pendingCount = tickets.filter((t) => t.status === 'PENDING_APPROVAL').length;

  async function handleResolveDispute() {
    if (!session) return;
    setResolving(true);
    setStages([]);
    setPlan(null);
    setGlobalError(null);

    try {
      await api.streamDisputeResolution(
        session.token,
        {
          orderId: selectedOrderId,
          sessionId,
          message: chatMessage,
          noReturnRequested,
        },
        {
          onStage: (stage) => setStages((prev) => [...prev, stage]),
          onPlan: (resolvedPlan) => setPlan(resolvedPlan),
          onError: (msg) => setGlobalError(msg),
        },
      );
      await loadData(session);
      const updatedTimeline = await api.getTimeline(session.token, selectedOrderId);
      setTimeline(updatedTimeline);
    } finally {
      setResolving(false);
    }
  }

  async function handleDecide(ticketId: string, decision: 'APPROVE' | 'REJECT') {
    if (!session) return;
    setDecidingId(ticketId);
    setGlobalError(null);
    try {
      const notes = reviewNotes[ticketId] || (decision === 'APPROVE' ? 'Verified gateway state & policy citations.' : 'Rejected after manual review.');
      await api.decideApproval(session.token, ticketId, decision, notes);
      await loadData(session);
      const updatedTimeline = await api.getTimeline(session.token, selectedOrderId);
      setTimeline(updatedTimeline);
    } catch (err) {
      setGlobalError(err instanceof Error ? err.message : 'Decision failed');
    } finally {
      setDecidingId(null);
    }
  }

  return (
    <div className="app-shell">
      {/* Cold-start banner for Render 512 MB free tier */}
      {!warmup && !warmupError && (
        <div className="banner banner-warming">
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <span className="spinner" />
            <span>Waking up OrderShield AI (Render 512 MB container cold-start can take ~30–50s on free tier)...</span>
          </div>
          <span className="mono">GET /api/health/warmup</span>
        </div>
      )}
      {warmup && (
        <div className="banner banner-ready">
          <span>
            <strong>Connected</strong> — Broker: <span className="mono">{warmup.sagaBroker}</span> · AI Engine:{' '}
            <span className="mono">{warmup.aiMode}</span> · {warmup.seededOrders} seeded orders
          </span>
          <span className="mono">{pendingCount || warmup.pendingApprovals} pending approval(s)</span>
        </div>
      )}
      {warmupError && (
        <div className="banner banner-error">
          <span>{warmupError}</span>
          <button className="btn btn-ghost" onClick={() => window.location.reload()}>Retry</button>
        </div>
      )}

      {globalError && (
        <div className="banner banner-error">
          <span>{globalError}</span>
          <button className="btn btn-ghost" onClick={() => setGlobalError(null)}>Dismiss</button>
        </div>
      )}

      <header className="topbar">
        <div className="brand">
          <div className="brand-mark">OS</div>
          <div>
            <h1>OrderShield AI</h1>
            <p>Spring Boot 4.2 · Spring AI 2.1 · Integer-Paise Saga &amp; Human-in-the-Loop Gate</p>
          </div>
        </div>

        <div className="role-switcher">
          <span className="muted" style={{ fontSize: 12 }}>Demo Role:</span>
          {DEMO_ACCOUNTS.map((acct) => (
            <button
              key={acct.email}
              className={`role-btn ${session?.email === acct.email ? 'active' : ''}`}
              onClick={() => switchDemoRole(acct.email)}
              title={`${acct.email} / demo1234`}
            >
              {acct.label}
            </button>
          ))}
          <button
            className="role-btn"
            type="button"
            onClick={() => setAccountLoginOpen((open) => !open)}
          >
            {session?.role === 'OPS_LEAD' ? 'OPS_LEAD Account' : 'Secure Account Login'}
          </button>
          {accountLoginOpen && (
            <form className="account-login" onSubmit={handleAccountLogin}>
              <input
                type="email"
                autoComplete="username"
                aria-label="Account email"
                placeholder="Account email"
                required
                value={accountEmail}
                onChange={(event) => setAccountEmail(event.target.value)}
              />
              <input
                type="password"
                autoComplete="current-password"
                aria-label="Account password"
                placeholder="Password"
                required
                value={accountPassword}
                onChange={(event) => setAccountPassword(event.target.value)}
              />
              <button className="role-btn" type="submit" disabled={accountLoginBusy}>
                {accountLoginBusy ? 'Signing in…' : 'Sign in'}
              </button>
            </form>
          )}
        </div>
      </header>

      <nav className="tabs">
        <button className={`tab-btn ${tab === 'chat' ? 'active' : ''}`} onClick={() => setTab('chat')}>
          Customer Dispute Chat
        </button>
        <button className={`tab-btn ${tab === 'orders' ? 'active' : ''}`} onClick={() => setTab('orders')}>
          Order &amp; Saga Inspector ({orders.length})
        </button>
        <button className={`tab-btn ${tab === 'approvals' ? 'active' : ''}`} onClick={() => setTab('approvals')}>
          Ops Approval Queue
          {pendingCount > 0 && <span className="pill-count">{pendingCount}</span>}
        </button>
      </nav>

      {/* TAB 1: Customer Dispute Chat */}
      {tab === 'chat' && (
        <div className="grid-2">
          <section className="card">
            <h2>
              Submit Dispute Request
              <span className="mono muted">{sessionId}</span>
            </h2>

            <div className="form-group">
              <label htmlFor="order-select">Select Order</label>
              <select
                id="order-select"
                value={selectedOrderId}
                onChange={(e) => setSelectedOrderId(e.target.value)}
              >
                {orders.map((o) => (
                  <option key={o.orderId} value={o.orderId}>
                    {o.orderId} · {o.marketplace} · {formatPaise(o.totalPaise)} · {o.sagaStatus}
                  </option>
                ))}
              </select>
            </div>

            <div className="form-group">
              <label htmlFor="dispute-msg">
                Customer Message (PII like phone/email/UPI/PAN/Aadhaar is masked before LLM)
              </label>
              <textarea
                id="dispute-msg"
                rows={4}
                value={chatMessage}
                onChange={(e) => setChatMessage(e.target.value)}
              />
            </div>

            <label className="checkbox-row">
              <input
                type="checkbox"
                checked={noReturnRequested}
                onChange={(e) => setNoReturnRequested(e.target.checked)}
              />
              Request full refund without physical return (forces APPROVAL_REQUIRED gate)
            </label>

            <button
              className="btn btn-primary"
              disabled={resolving || !session || !chatMessage.trim()}
              onClick={handleResolveDispute}
            >
              {resolving ? 'Streaming Resolution...' : 'Resolve Dispute via SSE'}
            </button>

            <div style={{ marginTop: 14, fontSize: 12 }} className="muted">
              Quick tests: Try <span className="mono">ORD-AMZ-1002</span> (₹2,299 AUTO_SAFE),{' '}
              <span className="mono">ORD-AMZ-1001</span> (₹1,19,999 APPROVAL_REQUIRED), or{' '}
              <span className="mono">ORD-SAGA-9001</span> (Stuck Saga).
            </div>
          </section>

          <section className="card">
            <h2>
              Structured ResolutionPlan
              {plan && (
                <span className={`badge ${plan.requiresApproval ? 'badge-warn' : 'badge-safe'}`}>
                  {plan.riskTier}
                </span>
              )}
            </h2>

            {stages.length > 0 && (
              <div className="stage-list">
                {stages.map((s, idx) => (
                  <div key={`${s.step}-${idx}`} className="stage-item">
                    <strong className="mono">{s.step}</strong>: {s.message}
                  </div>
                ))}
              </div>
            )}

            {plan ? (
              <div className="plan-box">
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                  <strong>{plan.recommendedAction}</strong>
                  <span className="badge badge-info">{plan.aiEngine}</span>
                </div>

                <div className="plan-kv">
                  <div><span>Refund Amount</span><strong>{plan.refundFormatted} ({plan.refundAmountPaise} paise)</strong></div>
                  <div><span>Approval Ticket</span><strong className="mono">{plan.approvalTicketId || 'None'}</strong></div>
                  <div><span>Dispute Type</span><strong>{plan.disputeType}</strong></div>
                  <div><span>PII Tokens Masked</span><strong>{plan.piiRedactionsApplied}</strong></div>
                </div>

                <p style={{ fontSize: 13, margin: '8px 0' }}>{plan.customerMessage}</p>
                <p style={{ fontSize: 12 }} className="muted">{plan.rationale}</p>

                <div className="citation-row">
                  {plan.policyCitations.map((cid) => (
                    <span key={cid} className="badge badge-info mono">{cid}</span>
                  ))}
                </div>

                {plan.requiresApproval && (
                  <div style={{ marginTop: 12 }}>
                    <button className="btn btn-ghost" onClick={() => setTab('approvals')}>
                      Open Ops Approval Queue →
                    </button>
                  </div>
                )}
              </div>
            ) : (
              <p className="muted" style={{ fontSize: 13 }}>
                Submit a dispute on the left to inspect live SSE advisor stages, PII redaction count, policy citations, and risk-tier routing.
              </p>
            )}
          </section>
        </div>
      )}

      {/* TAB 2: Order & Saga Inspector */}
      {tab === 'orders' && (
        <div className="grid-2">
          <section className="card">
            <h2>Marketplace Orders</h2>
            <div className="table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>Order ID</th>
                    <th>Store</th>
                    <th>Total</th>
                    <th>Status</th>
                    <th>Saga</th>
                  </tr>
                </thead>
                <tbody>
                  {orders.map((o) => {
                    const isStuck = o.sagaStatus === 'INVENTORY_RESERVE_FAILED' || o.orderStatus === 'STUCK_SAGA';
                    return (
                      <tr
                        key={o.orderId}
                        className={`clickable ${o.orderId === selectedOrderId ? 'selected' : ''}`}
                        onClick={() => setSelectedOrderId(o.orderId)}
                      >
                        <td className="mono">
                          {o.orderId}
                          {isStuck && <span className="badge badge-danger" style={{ marginLeft: 6 }}>STUCK</span>}
                        </td>
                        <td>{o.marketplace}</td>
                        <td className="mono">{formatPaise(o.totalPaise)}</td>
                        <td><span className="badge badge-info">{o.orderStatus}</span></td>
                        <td>
                          <span className={`badge ${isStuck ? 'badge-danger' : 'badge-safe'}`}>
                            {o.sagaStatus}
                          </span>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </section>

          <section className="card">
            <h2>
              Saga Inspector — <span className="mono">{selectedOrderId}</span>
            </h2>
            {timeline ? (
              <>
                <div className="plan-kv" style={{ marginTop: 0 }}>
                  <div><span>Total</span><strong className="mono">{formatPaise(timeline.order.totalPaise)}</strong></div>
                  <div><span>Refunded</span><strong className="mono">{formatPaise(timeline.order.refundedPaise)}</strong></div>
                  <div><span>Open-Box / Split</span><strong>{timeline.order.openBoxDelivery ? 'OBD' : 'Std'} · {timeline.order.splitShipment ? 'Split' : 'Single'}</strong></div>
                  <div><span>Return Window</span><strong>{timeline.returnWindow.withinWindow ? 'ELIGIBLE' : 'CLOSED'}</strong></div>
                </div>
                <p style={{ fontSize: 12 }} className="muted">{timeline.returnWindow.explanation}</p>

                <h2 style={{ marginTop: 16 }}>Saga Outbox Events ({timeline.sagaEvents.length})</h2>
                {timeline.sagaEvents.length === 0 ? (
                  <p className="muted" style={{ fontSize: 12 }}>No saga events recorded for this order.</p>
                ) : (
                  timeline.sagaEvents.map((ev) => (
                    <div
                      key={ev.eventId}
                      className={`timeline-item ${ev.status === 'FAILED' ? 'failed' : ''}`}
                    >
                      <div>
                        <strong className="mono">{ev.eventType}</strong>{' '}
                        <span className="badge badge-info">{ev.outboxState}</span>
                      </div>
                      <div className="muted">
                        Step: {ev.sagaStep} · Status: {ev.status} · {formatPaise(ev.amountPaise)}
                      </div>
                      {ev.errorReason && (
                        <div style={{ color: '#fda4af', marginTop: 2 }}>{ev.errorReason}</div>
                      )}
                    </div>
                  ))
                )}

                <h2 style={{ marginTop: 16 }}>Refund Ledger ({timeline.ledgerEntries.length})</h2>
                {timeline.ledgerEntries.length === 0 ? (
                  <p className="muted" style={{ fontSize: 12 }}>
                    Zero ledger mutations yet — APPROVAL_REQUIRED actions remain isolated until approved.
                  </p>
                ) : (
                  timeline.ledgerEntries.map((le) => (
                    <div key={le.ledgerId} className="timeline-item">
                      <strong className="mono">{le.entryType}</strong> · {formatPaise(le.amountPaise)}
                      <div className="muted">By {le.executedBy} · Key: <span className="mono">{le.idempotencyKey}</span></div>
                    </div>
                  ))
                )}
              </>
            ) : (
              <p className="muted">Select an order to inspect saga outbox events and ledger entries.</p>
            )}
          </section>
        </div>
      )}

      {/* TAB 3: Ops Approval Queue */}
      {tab === 'approvals' && (
        <section className="card">
          <h2>
            Human-in-the-Loop Approval Queue
            <span className="muted" style={{ fontSize: 12, fontWeight: 400 }}>
              Active role: <strong>{session?.role ?? '—'}</strong> (Decide requires OPS_LEAD)
            </span>
          </h2>

          {session?.role === 'CUSTOMER' && (
            <p className="muted">Switch to <strong>Support Agent</strong> or <strong>Ops Lead</strong> above to view and manage approval tickets.</p>
          )}

          {tickets.length === 0 && session?.role !== 'CUSTOMER' && (
            <p className="muted">No approval tickets yet. Trigger a high-value refund, no-return refund, or stuck saga recovery.</p>
          )}

          {tickets.map((t) => {
            const isPending = t.status === 'PENDING_APPROVAL';
            return (
              <div key={t.ticketId} className="ticket-card">
                <div className="ticket-header">
                  <div>
                    <strong className="mono">{t.ticketId}</strong> · <span className="mono">{t.orderId}</span>{' '}
                    <span className={`badge ${t.riskTier === 'APPROVAL_REQUIRED' ? 'badge-warn' : 'badge-safe'}`}>
                      {t.riskTier}
                    </span>{' '}
                    <span className={`badge ${
                      t.status === 'PENDING_APPROVAL'
                        ? 'badge-warn'
                        : t.status === 'REJECTED'
                        ? 'badge-danger'
                        : 'badge-safe'
                    }`}>
                      {t.status}
                    </span>
                  </div>
                  <strong className="mono" style={{ fontSize: 15 }}>{formatPaise(t.amountPaise)}</strong>
                </div>

                <div style={{ fontSize: 12 }} className="muted">
                  Action: <strong>{t.actionType}</strong> · Return Required: <strong>{t.returnRequired ? 'Yes' : 'No'}</strong> · Requested by {t.requestedBy}
                </div>
                <p style={{ fontSize: 13, margin: '8px 0' }}>{t.rationale}</p>

                <div className="citation-row">
                  {t.policyCitations.map((cid) => (
                    <span key={cid} className="badge badge-info mono">{cid}</span>
                  ))}
                  <span className="muted mono">Idem: {t.idempotencyKey}</span>
                </div>

                {isPending && session?.role === 'OPS_LEAD' && (
                  <div className="actions-row">
                    <input
                      type="text"
                      placeholder="Reviewer notes (optional)"
                      value={reviewNotes[t.ticketId] ?? ''}
                      onChange={(e) => setReviewNotes((prev) => ({ ...prev, [t.ticketId]: e.target.value }))}
                      style={{ flex: 1, minWidth: 200 }}
                    />
                    <button
                      className="btn btn-approve"
                      disabled={decidingId === t.ticketId}
                      onClick={() => handleDecide(t.ticketId, 'APPROVE')}
                    >
                      Approve &amp; Execute Ledger
                    </button>
                    <button
                      className="btn btn-reject"
                      disabled={decidingId === t.ticketId}
                      onClick={() => handleDecide(t.ticketId, 'REJECT')}
                    >
                      Reject
                    </button>
                  </div>
                )}

                {t.reviewerEmail && (
                  <div style={{ fontSize: 12, marginTop: 8 }} className="muted">
                    Decided by <strong>{t.reviewerEmail}</strong>: {t.reviewerNotes}
                  </div>
                )}
              </div>
            );
          })}
        </section>
      )}
    </div>
  );
}
