-- =============================================================================
-- OrderShield AI - pgvector Policy Store Schema
-- Uses 768 dimensions (compact, fast, free-tier friendly for Neon + 512 MB RAM)
-- =============================================================================

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS hstore;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

CREATE TABLE IF NOT EXISTS policy_documents (
    id        UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    content   TEXT NOT NULL,
    metadata  JSONB NOT NULL DEFAULT '{}'::jsonb,
    embedding vector(768)
);

CREATE INDEX IF NOT EXISTS idx_policy_documents_embedding_hnsw
    ON policy_documents USING hnsw (embedding vector_cosine_ops);

CREATE INDEX IF NOT EXISTS idx_policy_documents_metadata_gin
    ON policy_documents USING gin (metadata);
