-- The knowledge base: the policy documents an admin uploads, and the pieces of them that get
-- searched.
--
-- Two tables in two schemas, because they belong to two services. The document is business data
-- owned by the backend - who uploaded it, what it is called, whether it has been indexed - and
-- lives in "public". The chunks and their embeddings are the AI service's working copy of the same
-- text and live in "ai". Flyway creates both, so the database keeps a single migration history.

CREATE TABLE public.kb_documents (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- What an admin calls it in the list. Not the filename: "Refund policy 2026" reads better
    -- than "refunds-v3-FINAL(2).pdf", and the filename is kept beside it anyway.
    title         varchar(200) NOT NULL,
    filename      varchar(255) NOT NULL,
    content_type  varchar(100) NOT NULL,
    size_bytes    integer      NOT NULL,
    -- The file itself. In the database rather than on a disk because this application is one
    -- process on a platform with no persistent disk, and because a document and its status then
    -- cannot disagree: a reindex re-reads exactly the bytes that were uploaded.
    --
    -- The limit is 10 MB, enforced in the backend before a byte is stored (see KbProperties) and
    -- by Spring's own multipart limits before that. It is not a CHECK constraint because a
    -- request that has already been read into memory and sent to the database is a request whose
    -- cost has already been paid; the point of the limit is to refuse it earlier than this.
    content       bytea        NOT NULL,
    -- PENDING: stored, not indexed yet - which is also what it says when the AI service is
    -- switched off, because the document is still worth keeping.
    -- INDEXED: chunk_count rows exist in ai.kb_chunks.
    -- FAILED: indexing was tried and error_message says what stopped it.
    status        varchar(20)  NOT NULL DEFAULT 'PENDING',
    -- Why indexing failed, for the admin who uploaded it. Never a stack trace.
    error_message text,
    chunk_count   integer      NOT NULL DEFAULT 0,
    uploaded_by   bigint       NOT NULL REFERENCES public.users (id),
    created_at    timestamptz  NOT NULL DEFAULT now(),
    updated_at    timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT kb_documents_status_check CHECK (status IN ('PENDING', 'INDEXED', 'FAILED')),
    CONSTRAINT kb_documents_title_check CHECK (btrim(title) <> ''),
    CONSTRAINT kb_documents_filename_check CHECK (btrim(filename) <> ''),
    CONSTRAINT kb_documents_content_type_check CHECK (content_type IN (
        'application/pdf', 'text/plain', 'text/markdown')),
    CONSTRAINT kb_documents_size_bytes_check CHECK (size_bytes > 0),
    CONSTRAINT kb_documents_chunk_count_check CHECK (chunk_count >= 0),
    -- A document that failed has to say why, and one that has not failed has nothing to say.
    -- Without this, "FAILED" with no message would be a dead end for whoever uploaded it.
    CONSTRAINT kb_documents_error_message_check CHECK (
        (status = 'FAILED') = (error_message IS NOT NULL)
        AND (error_message IS NULL OR btrim(error_message) <> '')),
    -- Chunks exist only for a document that was indexed. A PENDING document with 7 chunks would
    -- mean the two halves of this feature had disagreed about what happened.
    CONSTRAINT kb_documents_chunks_only_when_indexed_check CHECK (
        status = 'INDEXED' OR chunk_count = 0)
);

-- The admin list is "newest first", and the only list there is.
CREATE INDEX kb_documents_created_at_idx ON public.kb_documents (created_at DESC, id DESC);

CREATE TABLE ai.kb_chunks (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- ON DELETE CASCADE, and this is the authoritative way a document's chunks are removed:
    -- deleting the document deletes them, in the same transaction, whether the backend, a
    -- migration or a person at a psql prompt did the deleting. The AI service also offers
    -- DELETE /v1/kb/documents/{id}; it exists because the AI service owns this schema and should
    -- be able to clear it, but nothing in the backend calls it on a delete, because the cascade
    -- has already happened by then. Belt and braces, and the braces are here.
    document_id     bigint      NOT NULL REFERENCES public.kb_documents (id) ON DELETE CASCADE,
    -- 0, 1, 2 ... in the order the text was cut. Together with the document it is what a citation
    -- points at, so the pair has to be unique.
    chunk_index     integer     NOT NULL,
    content         text        NOT NULL,
    -- 768 numbers, because that is what every provider in this service promises (see
    -- EMBEDDING_DIMENSIONS in app/llm/base.py). It is a contract, not a preference: Gemini answers
    -- with 3072 unless asked otherwise and Ollama's models have sizes of their own, and all of
    -- them are cut or refused to fit this column. A column of another size would mean every
    -- embedding already stored is unreadable, so changing it is a migration that re-embeds
    -- everything - which is why the number is written into the code rather than configured.
    embedding       vector(768) NOT NULL,
    -- Which model produced it, as the provider named it. Two embeddings from different models are
    -- not comparable, so this is what tells you that a search returning nonsense is really a
    -- knowledge base indexed by one model and queried by another.
    embedding_model varchar(100) NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT kb_chunks_document_id_chunk_index_key UNIQUE (document_id, chunk_index),
    CONSTRAINT kb_chunks_chunk_index_check CHECK (chunk_index >= 0),
    CONSTRAINT kb_chunks_content_check CHECK (btrim(content) <> '')
);

-- HNSW rather than IVFFlat: it needs no training pass over existing rows, which matters for a
-- table that starts empty and is written to a document at a time, and it answers faster at the
-- recall this feature needs.
--
-- vector_cosine_ops, and not vector_l2_ops, because every embedding stored here has been
-- normalised to unit length (fit_to_dimensions does it). On unit vectors cosine distance and L2
-- distance rank results identically, so the choice is about what the numbers mean rather than
-- about the order: cosine distance is 0 for "the same direction" and 1 for "unrelated", which is
-- the scale RAG_MIN_SCORE is expressed on and the scale a person reading a score can judge. An L2
-- distance of 0.94 says nothing to anybody. It also keeps the index honest if a provider is ever
-- added whose vectors are not normalised - cosine ignores length, L2 does not.
CREATE INDEX kb_chunks_embedding_idx ON ai.kb_chunks
    USING hnsw (embedding vector_cosine_ops);
