CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS aftercare_device_document_vector (
    org_id uuid NOT NULL,
    device_model text NOT NULL,
    embedding_model text NOT NULL,
    chunk_key text NOT NULL,
    embedding vector(1024) NOT NULL,
    PRIMARY KEY (org_id, device_model, embedding_model, chunk_key)
);
