# OrderShield AI (`Pavaneswar630/ordershield-ai`)

A production-grade **Spring Boot 4.2 + Spring AI 2.1** marketplace order resolution, returns, and saga-recovery service modeled on Amazon.in and Flipkart—engineered specifically for **zero-cost cloud deployment** (**Render 512 MB** + **Neon PostgreSQL `pgvector`** + **Google Gemini API** + **Vercel React/TS UI**), with an optional local `docker-compose.yml` profile for **Apache Kafka (KRaft)** + **Redis**.

---

## Architecture

```mermaid
flowchart LR
    UI["Vercel React + TS UI"] -->|JWT + REST / SSE| API["ordershield-api (Spring Boot 4.2)"]
    MCPClient["MCP Client"] -->|"POST /mcp (MODERN + Origin + Auth)"| MCP["ordershield-mcp"]
    API --> AGENT["ordershield-agent (Spring AI 2.1)"]
    API --> SAGA["ordershield-saga (Paise + Outbox)"]
    MCP --> SAGA
    AGENT -->|PiiMaskingAdvisor -> SessionAdvisors -> PolicyRagAdvisor| GEMINI["Google Gemini API"]
    AGENT -->|Risk-Tiered @Tool Gate| SAGA
    SAGA --> PG[("Neon PostgreSQL + pgvector")]
    SAGA -.->|"Optional kafka profile"| KAFKA["Kafka (KRaft) + Redis"]
```

### Multi-Module Gradle Layout (Java 21)

| Module | Responsibility |
| --- | --- |
| `ordershield-saga` | Integer-paise money math (`MoneyPaise`, zero float/double), Flyway SQL migrations, `OrderQueryService`, `ApprovalGateService`, `IdempotencyService` (Postgres `UNIQUE` + optional Redis), transactional outbox poller (`FOR UPDATE SKIP LOCKED`), and optional `@Profile("kafka")` bridge. |
| `ordershield-agent` | `ResolutionPlan` structured output, `PiiMaskingAdvisor` (Indian phone/email/Aadhaar/PAN/UPI/card redaction), `PolicyRagAdvisor` (`PgVectorStore` filtered by marketplace, category, and effective date), Spring AI 2.1 Session API (`SessionAdvisors` with JDBC persistence + turn-aware compaction), and risk-tiered `@Tool` callbacks. |
| `ordershield-mcp` | Spring AI 2.1 MCP Server (`spring.ai.mcp.server.protocol=MODERN`, `/mcp`) exposing read-only diagnostics (`getOrderTimeline`, `inspectSagaEvents`, `verifyReturnWindow`) and gated approval-backed tools (`issueFullRefundWithoutReturn`, `triggerSagaCompensation`) protected by `McpOriginAndAuthFilter`. |
| `ordershield-api` | Executable Spring Boot app with stateless HS256 JWT/RBAC (`CUSTOMER`, `SUPPORT_AGENT`, `OPS_LEAD`), bounded rate limiting, REST + SSE streaming endpoints, Actuator/Micrometer/Prometheus metrics, and idempotent `DemoDataSeeder`. |
| `ordershield-eval` | JUnit 5 evaluation tests (`@Tag("eval")`) verifying integer-paise invariants, PII redaction, risk-tier routing (`₹5,000.00` boundary), policy filter grounding, and Spring AI evaluator readiness. |
| `frontend/` | Lightweight React 19 + TypeScript + Vite dashboard (Cold-start banner, Demo Role switcher, Dispute Chat over SSE, Order/Saga Inspector, Ops Approval Queue). |

---

## Human-in-the-Loop Approval Gate

| Risk Tier | Trigger Rules | Ledger Mutation |
| --- | --- | --- |
| `AUTO_SAFE` | Standard return-backed refund **≤ ₹5,000.00** (`500_000` paise) | Executes atomically into `refund_ledger` + `AUTO_EXECUTED` ticket |
| `APPROVAL_REQUIRED` | Refunds **> ₹5,000.00**, **no-return refunds**, or **stuck saga compensation** | Writes `PENDING_APPROVAL` ticket only. **Never** mutates `refund_ledger` until `POST /api/approvals/{id}/decide` approves as `OPS_LEAD` |

---

## Demo Credentials & Seed Data

`DemoDataSeeder` (`ApplicationRunner`, `INSERT ... ON CONFLICT DO NOTHING`) seeds on startup:

- **Demo Users** (password for all: `demo1234`)
  - `customer@demo.com` (`CUSTOMER`)
  - `agent@demo.com` (`SUPPORT_AGENT`)
  - `ops-lead@demo.com` (`OPS_LEAD`)
- **10 Realistic Marketplace Orders** including:
  - `ORD-AMZ-1001`: MacBook Air M4 open-box serial mismatch (₹1,19,999.00 → `APPROVAL_REQUIRED`)
  - `ORD-AMZ-1002`: Apparel return within 10-day window (₹2,299.00 → `AUTO_SAFE`)
  - `ORD-AMZ-1003`: Split-shipment SLA breach (>72h delayed second parcel)
  - `ORD-FLK-2002`: 55" 4K QLED TV transit damage (no-return candidate)
  - **`ORD-SAGA-9001`**: Stuck saga (`PAYMENT_CAPTURED` + `INVENTORY_RESERVE_FAILED`, ₹17,999.00) with pre-seeded `PENDING_APPROVAL` ticket `TKT-SAGA9001`
- **7 Active Policies** (`policy_catalog` + `pgvector` table `policy_documents`, 768-dim HNSW index)

---

## Build & Test Commands

> Requires **JDK 21** and **Gradle 8.14+** (or run `gradle wrapper` once to generate `gradlew`/`gradle-wrapper.jar`).

```bash
# Run all tests including ordershield-eval
gradle test

# Run only evaluation suites
gradle :ordershield-eval:eval

# Build Render-ready fat jar
gradle :ordershield-api:bootJar
```

### Frontend Dev & Build

```bash
cd frontend
npm install
npm run dev    # http://localhost:5173 (proxies /api and /mcp to localhost:8080)
npm run build  # Type-checks and produces dist/
```

---

## Local Docker Compose

### Default Mode (Zero Broker — Transactional Outbox Poller)

```bash
cp .env.example .env
# Add your GEMINI_API_KEY in .env (or add SPRING_PROFILES_ACTIVE=local,nokey to test without Gemini)
docker compose up --build
```

### Optional Kafka (KRaft) + Redis Profile

```bash
SPRING_PROFILES_ACTIVE=local,kafka APP_SAGA_BROKER=kafka APP_REDIS_ENABLED=true \
  docker compose --profile kafka up --build -d
```

---

## Required Environment Variables

| Variable | Required | Default / Notes |
| --- | --- | --- |
| `GEMINI_API_KEY` | For live AI/RAG | Google AI Studio free-tier API key (`gemini-2.5-flash` + `gemini-embedding-001` at 768 dims). Use profile `nokey` for deterministic fallback mode. |
| `DATABASE_URL` | **Yes** | JDBC URL, e.g. `jdbc:postgresql://<neon-host>/ordershield?sslmode=require` |
| `DATABASE_USERNAME` | **Yes** | Neon / Postgres username |
| `DATABASE_PASSWORD` | **Yes** | Neon / Postgres password |
| `JWT_SECRET` | **Yes (prod)** | Random string ≥ 32 bytes for HS256 JWT signing |
| `CORS_ALLOWED_ORIGINS` | Yes (prod) | Your Vercel domain, e.g. `https://ordershield-ai.vercel.app` |
| `MCP_ALLOWED_ORIGINS` | Yes (prod) | Comma-separated allowlist validated by `McpOriginAndAuthFilter` |
| `MCP_API_KEY` | Recommended | Shared secret for external MCP clients via `X-MCP-API-Key` header |
| `APP_SAGA_BROKER` | No | `outbox` (default) or `kafka` |
| `APP_REDIS_ENABLED` | No | `false` (default) or `true` |

---

## Free-Tier Deployment Steps (Neon + Render + Vercel)

### 1. Neon PostgreSQL (`pgvector`)
1. Create a free Neon project and database named `ordershield`.
2. Copy the **pooled/direct** connection host and credentials (`sslmode=require`).
3. Flyway automatically runs `V1__init_ordershield_schema.sql`, `V2__init_pgvector_policies.sql` (`CREATE EXTENSION vector`), and `V3__init_spring_ai_sessions.sql` on boot.

### 2. Render Web Service (512 MB Docker Container)
1. Push `Pavaneswar630/ordershield-ai` to GitHub.
2. On Render, create **New → Web Service → Docker** pointing to the repo root `Dockerfile`.
3. Choose the **Free (512 MB RAM)** instance type. The container ships with:
   ```text
   -XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=35.0 -XX:+UseSerialGC -XX:MaxMetaspaceSize=128m -Xss256k
   ```
4. Set environment variables (`SPRING_PROFILES_ACTIVE=prod`, `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `GEMINI_API_KEY`, `JWT_SECRET`, `CORS_ALLOWED_ORIGINS`, `MCP_ALLOWED_ORIGINS`, `MCP_API_KEY`).
5. Health check path: `/actuator/health/readiness`.

### 3. Vercel Frontend
1. Import the repo into Vercel and set **Root Directory** to `frontend`.
2. Add env var `VITE_API_BASE_URL=https://<your-render-service>.onrender.com`.
3. Deploy! The built-in **Cold-Start Banner** polls `GET /api/health/warmup` until the Render container wakes up.

---

## MCP Endpoint Usage (`MODERN` Protocol)

Endpoint: `POST /mcp` (stateless, requires `Origin` in allowlist + either `Authorization: Bearer <JWT>` with `SUPPORT_AGENT`/`OPS_LEAD` role or `X-MCP-API-Key`).

Exposed tools:
- Read-only: `getOrderTimeline`, `inspectSagaEvents`, `verifyReturnWindow`
- Gated (`PENDING_APPROVAL` only): `issueFullRefundWithoutReturn`, `triggerSagaCompensation`
