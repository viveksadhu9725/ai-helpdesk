-- One row per call to a language model, written by the AI service. The backend owns every
-- migration so the database keeps a single history, but nothing here reads this table yet: it is
-- how the AI service can be asked afterwards what it did, how long it took and what it cost.
--
-- There is no foreign key to a ticket on purpose. A call belongs to a feature, not to a row, and
-- the record of what the service did should outlive the ticket it was about.

CREATE TABLE ai.llm_calls (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- What the call was for. Each one loads a prompt of its own, except embedding, which has none.
    feature        varchar(20) NOT NULL,
    provider       varchar(20) NOT NULL,
    -- The model as it was asked for, not a family: "gemini-3.5-flash-lite", not "gemini". Which
    -- model answered is the first question when the answers change and nothing else did.
    model          varchar(100) NOT NULL,
    -- Which version of the feature's prompt was used, for example "classify_v1". Empty for a call
    -- that uses no prompt at all.
    prompt_version varchar(50),
    latency_ms     integer     NOT NULL,
    -- What the provider said it counted. Empty when it said nothing, which is the usual case for
    -- an embedding and for a call that failed before it was answered.
    input_tokens   integer,
    output_tokens  integer,
    success        boolean     NOT NULL,
    -- Why it failed, in the AI service's own words: "timeout", "refused", "transport". Never the
    -- prompt or the answer - this table is read by people looking at the service, not at a ticket.
    error          text,
    created_at     timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT llm_calls_feature_check CHECK (feature IN (
        'classify', 'suggest_reply', 'summarize', 'chat', 'embed')),
    CONSTRAINT llm_calls_provider_check CHECK (provider IN ('gemini', 'ollama', 'fake')),
    CONSTRAINT llm_calls_model_check CHECK (btrim(model) <> ''),
    -- A failure has to say why, and a success has nothing to say: a row that only states that
    -- something went wrong explains nothing, and explaining is the whole point of the table.
    CONSTRAINT llm_calls_error_check CHECK (
        success <> (error IS NOT NULL) AND (error IS NULL OR btrim(error) <> '')),
    -- Negative time, or negative tokens, means the writer is broken rather than the model slow.
    CONSTRAINT llm_calls_latency_ms_check CHECK (latency_ms >= 0),
    CONSTRAINT llm_calls_input_tokens_check CHECK (input_tokens >= 0),
    CONSTRAINT llm_calls_output_tokens_check CHECK (output_tokens >= 0)
);

-- Every question this table answers starts with a stretch of time: what the service did today, how
-- slow it was this week, what failed since the model changed.
CREATE INDEX llm_calls_created_at_idx ON ai.llm_calls (created_at DESC, id DESC);
