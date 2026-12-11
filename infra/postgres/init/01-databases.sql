-- One database per service (microservice rule: no shared tables).
-- Runs once, when the postgres volume is first created.

CREATE DATABASE agent_db;   -- agent-service: chat memory, vectors, workflow state, audit
CREATE DATABASE orders_db;  -- order-mcp-server: orders
CREATE DATABASE auth_db;    -- auth-server: OAuth2 clients and authorizations

\connect agent_db
CREATE EXTENSION IF NOT EXISTS vector;
