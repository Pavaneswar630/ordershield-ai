import type {
  AuthSession,
  OrderRecord,
  OrderTimeline,
  ResolutionPlan,
  ResolutionTicket,
  StreamStageEvent,
  WarmupStatus,
} from './types';

const API_BASE = (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/$/, '') ?? '';

async function request<T>(path: string, init?: RequestInit, token?: string): Promise<T> {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...((init?.headers as Record<string, string> | undefined) ?? {}),
  };
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  const res = await fetch(`${API_BASE}${path}`, { ...init, headers });
  if (!res.ok) {
    let message = `HTTP ${res.status}`;
    try {
      const errBody = await res.json();
      message = errBody.message || errBody.error || message;
    } catch {
      // ignore non-JSON error bodies
    }
    throw new Error(message);
  }
  return res.json() as Promise<T>;
}

export const api = {
  warmup(): Promise<WarmupStatus> {
    return request<WarmupStatus>('/api/health/warmup');
  },

  login(email: string, password: string): Promise<AuthSession> {
    return request<AuthSession>('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email, password }),
    });
  },

  listOrders(token: string, sagaStatus?: string): Promise<OrderRecord[]> {
    const qs = sagaStatus ? `?sagaStatus=${encodeURIComponent(sagaStatus)}` : '';
    return request<OrderRecord[]>(`/api/orders${qs}`, undefined, token);
  },

  getTimeline(token: string, orderId: string): Promise<OrderTimeline> {
    return request<OrderTimeline>(`/api/orders/${encodeURIComponent(orderId)}/timeline`, undefined, token);
  },

  listApprovals(token: string, status?: string): Promise<ResolutionTicket[]> {
    const qs = status ? `?status=${encodeURIComponent(status)}` : '';
    return request<ResolutionTicket[]>(`/api/approvals${qs}`, undefined, token);
  },

  decideApproval(
    token: string,
    ticketId: string,
    decision: 'APPROVE' | 'REJECT',
    notes: string,
  ): Promise<ResolutionTicket> {
    return request<ResolutionTicket>(
      `/api/approvals/${encodeURIComponent(ticketId)}/decide`,
      {
        method: 'POST',
        body: JSON.stringify({ decision, notes }),
      },
      token,
    );
  },

  async streamDisputeResolution(
    token: string,
    payload: {
      orderId: string;
      sessionId: string;
      message: string;
      noReturnRequested: boolean;
      requestedRefundPaise?: number;
    },
    handlers: {
      onStage: (stage: StreamStageEvent) => void;
      onPlan: (plan: ResolutionPlan) => void;
      onError: (message: string) => void;
    },
  ): Promise<void> {
    const res = await fetch(`${API_BASE}/api/disputes/stream`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
        Accept: 'text/event-stream',
      },
      body: JSON.stringify(payload),
    });

    if (!res.ok || !res.body) {
      handlers.onError(`Resolution stream failed (HTTP ${res.status})`);
      return;
    }

    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';

    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });

      const chunks = buffer.split('\n\n');
      buffer = chunks.pop() ?? '';

      for (const chunk of chunks) {
        let eventName = 'message';
        const dataLines: string[] = [];
        for (const line of chunk.split('\n')) {
          if (line.startsWith('event:')) {
            eventName = line.slice(6).trim();
          } else if (line.startsWith('data:')) {
            dataLines.push(line.slice(5).trim());
          }
        }
        const dataRaw = dataLines.join('\n');
        if (!dataRaw) continue;
        try {
          const parsed = JSON.parse(dataRaw);
          if (eventName === 'stage') handlers.onStage(parsed as StreamStageEvent);
          else if (eventName === 'plan') handlers.onPlan(parsed as ResolutionPlan);
          else if (eventName === 'error') handlers.onError(parsed.error || 'Stream error');
        } catch {
          // ignore malformed keep-alive comments
        }
      }
    }
  },
};
