# OrderPilot

AI support assistant: Angular + Spring Boot 4 + Spring AI 2.0.

## Phase 0 — Setup

### Prerequisites
- Java 21, Maven 3.9+, Docker Desktop, Node.js 22 LTS
- An OpenAI API key

### 1. Start the infrastructure
```bash
cp .env.example .env          # then put your real OPENAI_API_KEY in .env
docker compose up -d
docker compose ps             # postgres, redis, kafka should be "healthy"/"running"
```

Check that pgvector is installed:
```bash
docker compose exec postgres psql -U orderpilot -d agent_db -c "\dx"
# expect a row for "vector"
```

### 2. Run agent-service
Set `OPENAI_API_KEY` in your IDE run configuration (or export it in the terminal), then:
```bash
mvn -pl agent-service spring-boot:run
```

Test:
```bash
curl http://localhost:8080/actuator/health        # {"status":"UP"}
curl http://localhost:8080/api/ai/ping            # {"answer":"OrderPilot is alive."}
```

### 3. Run the other two service skeletons
They only start and report health for now; their real code comes in Phase 3 (MCP server) and Phase 5 (auth server).
```bash
mvn -pl order-mcp-server spring-boot:run          # port 8081
mvn -pl auth-server spring-boot:run               # port 9000
curl http://localhost:8081/actuator/health        # {"status":"UP"}
curl http://localhost:9000/actuator/health        # {"status":"UP"}
```

### 4. Create the Angular app (run from the repo root, so it lands in ./web)
```bash
npm install -g @angular/cli@22
ng new web --routing --style=scss --ssr=false --skip-git
cd web && ng serve --host 127.0.0.1                # http://127.0.0.1:4200 (from Phase 5)
```

### Done when
- [ ] `mvn clean install` at the root builds all 3 modules
- [ ] `docker compose ps` shows all 3 containers up
- [ ] order-mcp-server (8081) and auth-server (9000) health checks return UP
- [ ] `\dx` in agent_db lists `vector`
- [ ] `/api/ai/ping` returns an answer from the model
- [ ] Angular default page opens on port 4200

## Phase 1 — Chat with an agent

### Debug agent-service in Docker
Start one agent-service replica with the JDWP port bound to localhost:
```bash
docker compose -f docker-compose.yml -f docker-compose.debug.yml --profile apps up -d --build --scale agent-service=1
```
In VS Code, select **Attach to AgentService container** from Run and Debug. Debugging uses port `5005` and does not suspend startup. Use a single replica while debugging; the debug port cannot be shared by scaled containers.

### Debug order-mcp-server in Docker
Start the infrastructure and the MCP server with the debug Compose override:
```bash
docker compose -f docker-compose.yml -f docker-compose.debug.yml --profile apps up -d --build --scale order-mcp-server=1 order-mcp-server
```
In VS Code, select **Attach to OrderMCPServer container** from Run and Debug. Debugging uses port `5006` and does not suspend startup. The JVM listener and host port mapping both use `5006`.

### What changed
- `agent-service`: streaming chat, JDBC chat memory (Postgres), structured output (`TicketSummary`), validation, ProblemDetail errors.
  Deleted: `ping/AiPingController.java` and `config/ChatClientConfig.java`.
- `agent-service/Dockerfile`, `.dockerignore`, `infra/nginx/nginx.conf`, `apps` profile in `docker-compose.yml`.
- `web/`: chat page (copy these files over your generated app; `app.config.ts`, `app.routes.ts`, `app.html` are replaced).

### API
| Method | Path | Purpose |
| --- | --- | --- |
| POST | `/api/chat` | Whole answer at once |
| POST | `/api/chat/stream` | SSE stream, each event `{"content":"..."}` |
| GET | `/api/chat/{conversationId}/history` | Conversation from Postgres |
| POST | `/api/chat/summary` | Structured output: `TicketSummary` JSON |

### Test the backend (agent-service running from the IDE on 8080)
```bash
ID=$(uuidgen)   # Windows PowerShell: $ID = [guid]::NewGuid()

curl -s -X POST localhost:8080/api/chat -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$ID\",\"message\":\"Hi, my name is Ravi and order 1042 is late.\"}"

curl -s -X POST localhost:8080/api/chat -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$ID\",\"message\":\"What is my name and which order did I mention?\"}"

curl -N -X POST localhost:8080/api/chat/stream -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$ID\",\"message\":\"Give me 3 tips for tracking a parcel.\"}"

curl -s localhost:8080/api/chat/$ID/history
curl -s -X POST localhost:8080/api/chat/summary -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$ID\"}"
```
Restart agent-service and call `/history` again: the conversation is still there.

### Test the UI
In `web/package.json` set `"start": "ng serve --host 127.0.0.1 --proxy-config proxy.conf.json"`, then `npm start` and open http://127.0.0.1:4200.

### Test statelessness (2 replicas behind nginx)
Stop the IDE run first (nginx uses port 8080).
```bash
docker compose --profile apps up -d --build --scale agent-service=2
docker compose ps                        # two agent-service containers + nginx
curl -s -D - -o /dev/null -X POST localhost:8080/api/chat -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$ID\",\"message\":\"Still remember me?\"}" | grep X-Upstream
```
Repeat the last command: `X-Upstream` alternates between two IPs, and both replicas remember the conversation.

### Done when
- [ ] Second message remembers the first (same conversationId)
- [ ] `curl -N .../stream` prints the answer in pieces
- [ ] History survives a restart
- [ ] `/summary` returns valid TicketSummary JSON
- [ ] Angular page streams the answer token by token, and reload keeps the chat
- [ ] Two replicas behind nginx both continue the same conversation

## Phase 2 — RAG

### What changed
- **Embeddings:** Gemini `gemini-embedding-001` at 768 dimensions (pgvector's HNSW index allows max 2000).
- **Vector store:** pgvector table `vector_store` in `agent_db` (created on startup).
- **Object storage:** RustFS (S3-compatible) in Docker; the app uses the standard AWS SDK S3 client.
- **Ingestion:** `POST /api/documents` → PDF pages → ~800-token chunks + metadata (`documentId`, `fileName`, `category`, `page_number`) → embeddings → pgvector. Original file kept in object storage.
- **Retrieval:** `RetrievalAugmentationAdvisor` = query rewriting → similarity search (top 4, threshold 0.5, optional category filter) → context added to the prompt. Sources come back with every answer.
- **Angular:** Documents page (upload, list, delete); chat shows source chips and a category filter.
- **Evaluation:** `RagEvaluationTest` scores 10 questions with `RelevancyEvaluator` and `FactCheckingEvaluator`.
- Sample PDFs: `docs/samples/returns-refund-policy.pdf`, `docs/samples/shipping-policy.pdf`.

### Setup
1. Add to `.env` and to your IDE run configuration: `GEMINI_API_KEY`, `EMBEDDING_MODEL=gemini-embedding-001`, `STORAGE_ACCESS_KEY`, `STORAGE_SECRET_KEY` (see `.env.example`).
2. `docker compose up -d` (starts RustFS too; console at http://localhost:9011).
3. Restart agent-service. On first start it creates the `vector_store` table, the `documents` table and the bucket.

### Test the backend
```bash
# Upload both sample PDFs
curl -s -F file=@docs/samples/returns-refund-policy.pdf -F category=returns-policy localhost:8080/api/documents
curl -s -F file=@docs/samples/shipping-policy.pdf      -F category=shipping-policy localhost:8080/api/documents
curl -s localhost:8080/api/documents

ID=$(uuidgen)
# Answer from the documents, with sources
curl -s -X POST localhost:8080/api/chat -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$ID\",\"message\":\"How long does a card refund take?\"}"

# Metadata filter: only shipping docs -> the refund answer should NOT be found
curl -s -X POST localhost:8080/api/chat -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$(uuidgen)\",\"message\":\"How long does a card refund take?\",\"category\":\"shipping-policy\"}"

# Not in any document -> "I don't know"
curl -s -X POST localhost:8080/api/chat -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$(uuidgen)\",\"message\":\"Do you offer gift wrapping?\"}"

# Look inside pgvector
docker compose exec postgres psql -U orderpilot -d agent_db \
  -c "select metadata->>'fileName' file, metadata->>'page_number' page, left(content, 60) from vector_store;"
```

### Run the RAG evaluation (calls the real models, ~40 requests)
```bash
mvn -pl agent-service test -Dsurefire.excludedGroups=none -Dgroups=eval
```
Prints each question with RELEVANT / GROUNDED and passes when at least 8 of 10 are both.

### Done when
- [ ] Both PDFs upload; `chunkCount` > 0; files visible in the RustFS console
- [ ] Policy answers are correct and show the right source file and page
- [ ] Category filter changes what is found
- [ ] A question outside the documents gets "I don't know"
- [ ] Deleting a document removes its rows from `vector_store`
- [ ] Evaluation test passes (8/10 or better)
- [ ] With 2 replicas: upload through one request, ask through others: both pods answer from the same documents

## Phase 3 — MCP server

### What changed
- `order-mcp-server` (port 8081) is now a **stateless MCP server** (`spring.ai.mcp.server.protocol=STATELESS`, endpoint `/mcp`).
- Data in its own database `orders_db`: `orders`, `order_items`, `return_requests`, plus 6 sample orders (`data.sql`).
- **Tools** (`@McpTool`): `get_order_status`, `list_customer_orders` (read-only), `create_return_request` (write).
- **Resources** (`@McpResource`): `order://{orderNumber}` (template) and `policy://returns` (static).
- **Prompt** (`@McpPrompt`): `investigate_order`.
- Business rules (return windows, fees) live in `ReturnPolicy.java`, not in the LLM.
- `order-mcp-server/Dockerfile`, Compose service, and nginx route `/mcp` for the replica test.

### Sample data (dates are relative to the day the DB was first seeded)
| Order | Customer | Status | Category | Expected return result |
| --- | --- | --- | --- | --- |
| OP-1042 | ravi | SHIPPED | home | Refused: not delivered |
| OP-1043 | ravi | DELIVERED 10 days ago | electronics | CHANGED_MIND allowed (15-day window), refund 7,900 |
| OP-1044 | ravi | DELIVERED 40 days ago | fashion | Refused: outside 30 days |
| OP-1045 | priya | PROCESSING | home | Refused: not delivered |
| OP-1046 | priya | DELIVERED 2 days ago | electronics | DAMAGED allowed, refund 12,499 |
| OP-1047 | priya | CANCELLED | fashion | Refused |

### Test 1: raw JSON-RPC with curl (server running from the IDE on 8081)
```bash
H='-H Content-Type:application/json -H Accept:application/json,text/event-stream -H MCP-Protocol-Version:2025-11-25'

curl -s -X POST localhost:8081/mcp $H -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'

curl -s -X POST localhost:8081/mcp $H -d '{"jsonrpc":"2.0","id":2,"method":"tools/call",
  "params":{"name":"get_order_status","arguments":{"orderNumber":"OP-1042"}}}'

curl -s -X POST localhost:8081/mcp $H -d '{"jsonrpc":"2.0","id":3,"method":"tools/call",
  "params":{"name":"create_return_request","arguments":{"orderNumber":"OP-1044","reason":"CHANGED_MIND"}}}'
```

### Test 2: MCP Inspector (official MCP debugging UI)
```bash
npx @modelcontextprotocol/inspector
```
Transport **Streamable HTTP**, URL `http://localhost:8081/mcp`, Connect. Check the Tools, Resources and Prompts tabs and call each one.

### Test 3: use it from a real AI client (VS Code + Copilot agent mode)
`.vscode/mcp.json`:
```json
{ "servers": { "orderpilot-orders": { "type": "http", "url": "http://localhost:8081/mcp" } } }
```
Ask in agent mode: "What is the status of order OP-1042?"

### Test 4: two replicas behind nginx
```bash
docker compose --profile apps up -d --build --scale agent-service=2 --scale order-mcp-server=2
curl -s -D - -o /dev/null -X POST localhost:8080/mcp $H -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}' | grep X-Upstream
```
Repeat: `X-Upstream` alternates and every call works (no session needed). Also connect MCP Inspector to `http://localhost:8080/mcp`.

### Done when
- [ ] `tools/list` shows 3 tools; Inspector shows 2 resources and 1 prompt
- [ ] `get_order_status` returns real rows from `orders_db`
- [ ] `create_return_request` follows the table above (and refuses a second request for the same order)
- [ ] An AI client (VS Code or Inspector) can call the tools
- [ ] Two replicas behind nginx both answer

### Phase 3 follow-up — business rules table (`app_rules`)
Return-policy numbers moved from Java constants to a generic rules table in `orders_db`, cached per pod.

| rule_group | rule_key | scope | rule_value | value_type |
| --- | --- | --- | --- | --- |
| returns | window_days | * | 30 | INT |
| returns | window_days | electronics | 15 | INT |
| returns | damage_report_hours | * | 48 | INT |
| returns | change_of_mind_fee_inr | * | 99.00 | DECIMAL |

- Lookup: exact scope first (e.g. `electronics`), then `*`. A missing rule fails loudly.
- Cache: Caffeine, 5-minute TTL per pod (`spring.cache.caffeine.spec`). Clear one pod at once: `curl -X DELETE localhost:8081/actuator/caches/appRules`.
- Seed uses `ON CONFLICT DO NOTHING`, so values you change are never overwritten by a restart.

Test:
```bash
docker compose exec postgres psql -U orderpilot -d orders_db -c \
  "UPDATE app_rules SET rule_value='5', updated_at=now(), updated_by='you' WHERE rule_group='returns' AND rule_key='window_days' AND scope='electronics';"
curl -X DELETE localhost:8081/actuator/caches/appRules
# OP-1043 (electronics, delivered 10 days ago) is now refused; read policy://returns in Inspector: it says 5 days.
# Set it back to 15 afterwards.
```

## Phase 4 — MCP client and tool calling

### What changed
- `agent-service` is now an **MCP client** of `order-mcp-server` (`spring-ai-starter-mcp-client`, connection `orders` → `ORDERS_MCP_URL`, endpoint `/mcp`).
- The agent's tools = the 3 remote MCP tools + 1 local `@Tool` (`get_current_date`). The startup log lists them: `Agent tools: [...]`.
- Tool calls are shown live in the chat ("⚙ Checking the order…"): every tool is wrapped, and the wrapper pushes a status event into the SSE stream. The wrapper removes its listener from the ToolContext before calling the MCP server (Spring AI otherwise sends ToolContext entries as MCP metadata).
- Temporary demo sign-in: "Signed in as ravi / priya" in the chat header; the id goes into the system prompt. **Phase 5 replaces this with the OAuth token.**
- Compose: `agent-service` waits for `order-mcp-server` and restarts until the MCP connection succeeds.

### Run order (IDE)
Start `order-mcp-server` first, then `agent-service` (it connects to the MCP server at startup).

### Test
```bash
ID=$(uuidgen)
chat() { curl -s -X POST localhost:8080/api/chat -H 'Content-Type: application/json' \
  -d "{\"conversationId\":\"$ID\",\"customerId\":\"ravi\",\"message\":\"$1\"}"; echo; }

chat "Where is my order OP-1042?"                 # get_order_status: SHIPPED, carrier, tracking
chat "What orders do I have?"                      # list_customer_orders
chat "I want to return OP-1043, I changed my mind" # agent asks to confirm (no tool call yet)
chat "Yes, please go ahead"                        # create_return_request: created, refund 7,900
chat "And return OP-1044 too, changed my mind"    # then confirm: refused (outside 30 days)
chat "How long do card refunds take?"              # RAG answer with sources (no tool)
```
In the UI, watch the "⚙ …" status line while tools run. In the `order-mcp-server` log you can see the incoming calls.

### Done when
- [ ] Startup log shows 4 tools
- [ ] Order questions are answered from `orders_db` via MCP
- [ ] Returns: the agent confirms first, then the server's rules decide (created vs refused)
- [ ] Policy questions still use RAG with sources
- [ ] The UI shows tool status while it works
- [ ] With 2 agent + 2 MCP replicas (`--scale agent-service=2 --scale order-mcp-server=2`) everything still works

### Phase 4 follow-up — confirm deductions before creating a return
- New MCP tool `preview_return` (read-only): eligibility, refund, deduction, `deductionMustBeAccepted`.
- `create_return_request` has a new parameter `acceptedDeductionInr`. If there is a deduction and this does not equal the current deduction, the server returns `CONFIRMATION_REQUIRED` and creates nothing.
- The agent's prompt now follows: confirm order + reason → preview → state refund and deduction, ask → create only after a clear yes.

Test (delete OP-1043's return first if you already created one:
`docker compose exec postgres psql -U orderpilot -d orders_db -c "delete from return_requests where order_number='OP-1043';"`)
```bash
chat "I want to return OP-1043, I changed my mind"   # preview: 99 INR deducted, refund 7,900, asks to confirm
chat "No, forget it"                                  # no return created
chat "Actually yes, I accept the 99 INR deduction"   # create_return_request(acceptedDeductionInr=99.00) -> REQUESTED
```
Server-side check without the agent (MCP Inspector or curl): call `create_return_request` for a CHANGED_MIND return without `acceptedDeductionInr` → `CONFIRMATION_REQUIRED`.

## Phase 5: OAuth2 security

| Piece | What it does |
|---|---|
| auth-server | Spring Authorization Server. Clients, users, tokens in `auth_db`; login session in Redis; one shared signing key |
| Angular | Authorization Code + PKCE (`angular-oauth2-oidc`); sends the access token to `/api` |
| agent-service | Resource server. User = token `sub`. `/api/documents` needs role ADMIN + scope `documents.write`. Conversations are owned by their first user |
| agent → MCP | Tool calls relay the **user's** token. Startup discovery (`tools/list`) uses agent-service's own client-credentials token (`mcp.discover`, can't call tools) |
| order-mcp-server | Resource server. `orders.read` / `orders.write` per tool (`@PreAuthorize`); customer from the token; other customers' orders look "not found" |

Users (password `password`): `ravi`, `priya` (CUSTOMER), `admin` (ADMIN).
### Accessing the app (from Phase 5)
1. `docker compose --profile apps up -d --build`
2. Check `http://localhost:8080/.well-known/openid-configuration` returns JSON (auth-server is up)
3. `cd web && ng serve --host 127.0.0.1`
4. Open **http://127.0.0.1:4200**, not `localhost:4200`. Spring Authorization Server rejects `localhost`
   redirect URIs, and auth-server's CORS allows only `http://127.0.0.1:4200` (a `localhost` origin gets 403 and a blank page).
5. You're redirected to `http://localhost:8080/login`. Sign in as `ravi` / `password` (or `priya`, or `admin` for Documents).
6. You return to the app signed in. Tokens last 30 minutes; after that you're sent to sign in again.

Kubernetes: set `AUTH_ISSUER` to the Ingress URL, mount the signing key from a Secret
(`AUTH_PRIVATE_KEY=file:/...`, `AUTH_PUBLIC_KEY=file:/...`), and set real `AGENT_CLIENT_SECRET` / redirect URIs. No code changes.

## Phase 6: Agentic workflow

| Pattern | Where | What it does |
|---|---|---|
| Routing | `workflow/IntentRouter` | One small LLM call classifies each message: POLICY_QUESTION (RAG only), ORDER_LOOKUP (read-only order tools), RETURN_REQUEST (workflow), GENERAL (memory only) |
| Orchestrator–workers | `workflow/RefundWorkflow.start` | Order check (MCP `preview_return`) and policy check (RAG) run in parallel; **code** decides the outcome |
| Evaluator–optimizer | `workflow/ReplyWriter` | Draft → review against the facts → rewrite (max 2) → reply. Fixed fallback text if the LLM fails |
| Human in the loop | Confirm/Cancel buttons, Approvals page | Customer presses **Confirm** (no LLM-interpreted "yes"). Refunds above `returns.approval_limit_inr` (5000) become PENDING_APPROVAL; staff approve/reject; the workflow resumes and tells the customer in their chat |

State is in `refund_workflows` (agent_db) with compare-and-set status changes, so a waiting workflow survives restarts and any pod can continue it.
The chat agent can no longer create returns itself; `create_return_request` and `admin_decide_return` are called only by workflow code, with the acting person's token.

Demo:
- `ravi`: "I want to return OP-1048, I changed my mind" → Confirm → approved automatically (1,400 INR)
- `priya`: "Return OP-1046, it arrived damaged" → Confirm → waits for approval → sign in as `admin` → Approvals → Approve → sign in as `priya`: the decision is in the chat

Seed dates are relative to the day the database was first created. If the demo orders are now outside the return window:
```
docker compose exec postgres psql -U orderpilot -d orders_db -c "UPDATE orders SET delivered_on = current_date - 1 WHERE order_number IN ('OP-1043','OP-1046','OP-1048'); DELETE FROM return_requests;"
```

### Live notifications (Phase 6 follow-up)
When staff approve or reject, the customer's open chat updates immediately.
`GET /api/notifications/stream` (SSE, one per tab) → the decision is published to Redis channel
`orderpilot:notifications` → every agent-service pod receives it and pushes to the connections it holds.
Works with any number of replicas; 25-second heartbeats keep idle connections open through nginx.

## Phase 7a: Reliability and cost

| Feature | Where | Notes |
|---|---|---|
| Fallback provider | `ai/ResilientChatModel`, `ai/ModelConfig` | Groq → Gemini (OpenAI-compatible endpoint, same `GEMINI_API_KEY`). Wraps the ChatModel, so memory/RAG advisors run once whichever model answers |
| Circuit breaker | Resilience4j, per pod | Opens at 50% failures of the last 10 calls (min 4); half-open after 30 s. Streaming falls back only if no token was sent yet |
| Timeouts / retries | `app.ai.*`, `spring.ai.retry.max-attempts: 2` | 30 s to first streamed token, 60 s per blocking call |
| Model routing | `smallChatClient` | Router and reply reviewer on `openai/gpt-oss-20b`; answers and reply drafts on `gpt-oss-120b` |
| Rate limit + daily budget | `ai/UsageLimits`, `ai/UsageAdvisor` (Redis) | 20 messages/min and 200k tokens/day per user → HTTP 429 with a message. Fails open if Redis is down |

Test the fallback: point Groq at a dead address and restart agent-service:
```
GROQ_BASE_URL=http://127.0.0.1:9 docker compose --profile apps up -d agent-service
```
Chat still answers (logs: `primary model failed ... using the fallback model`, then `Circuit breaker llm-large: CLOSED_TO_OPEN`).
Restore with `docker compose --profile apps up -d agent-service`.

## Phase 7b: Observability, semantic cache, long conversations

| Feature | Where | Notes |
|---|---|---|
| Metrics | Micrometer → Prometheus (http://localhost:9090) | Every replica scraped via Docker DNS (`infra/prometheus/prometheus.yml`) |
| Dashboard | Grafana (http://localhost:3000, admin/admin) | "OrderPilot – AI usage, cost and reliability": tokens and cost per user/model, LLM latency, fallbacks, circuit breakers, cache hit rate, limits |
| Traces | Zipkin (http://localhost:9411) | browser request → agent-service → LLM calls → MCP tool call → order-mcp-server, in one trace. Trace ids also in every log line |
| Cost per user | `ai/UsageMetrics`, `app.pricing` | USD from list prices per 1M tokens (Groq free tier costs nothing; this shows paid-plan cost) |
| Semantic cache | `cache/SemanticCache` (pgvector table `semantic_cache`) | Policy answers only (same for everyone); similarity ≥ 0.92, 24 h TTL, cleared when documents change |
| Long conversations | `memory/SummarizingChatMemory` | Over 20 messages: older ones summarized by the small model into one message; last 10 kept word for word |

`/actuator/*` is blocked at nginx; Prometheus scrapes the pods directly on the internal network.
