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
cd web && ng serve                                 # http://localhost:4200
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
In `web/package.json` set `"start": "ng serve --proxy-config proxy.conf.json"`, then `npm start` and open http://localhost:4200.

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
