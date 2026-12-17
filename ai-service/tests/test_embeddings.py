"""Turning a document's chunks into vectors, a batch of chunks at a time."""

from collections.abc import Sequence

import pytest

from app.llm.base import EMBEDDING_DIMENSIONS, LLMTransportError
from app.llm.fake import FakeProvider
from app.services.embeddings import EMBEDDING_BATCH_SIZE, embed_all


class CountingProvider(FakeProvider):
    """A fake provider that also counts how many separate calls to `embed` it was given."""

    def __init__(self) -> None:
        super().__init__()
        self.batches: list[int] = []

    async def embed(self, texts: Sequence[str]) -> list[list[float]]:
        self.batches.append(len(texts))
        return await super().embed(texts)


class ShortChangingProvider(FakeProvider):
    """Answers with fewer vectors than it was given texts - a real failure mode of a batch API."""

    async def embed(self, texts: Sequence[str]) -> list[list[float]]:
        answers = await super().embed(texts)
        return answers[:-1]


async def test_nothing_to_embed_is_no_call_at_all() -> None:
    provider = CountingProvider()

    assert await embed_all([], provider) == []
    assert provider.batches == []


async def test_every_chunk_gets_a_vector_of_the_agreed_size() -> None:
    chunks = [f"chunk {index}" for index in range(5)]

    vectors = await embed_all(chunks, FakeProvider())

    assert len(vectors) == 5
    assert all(len(vector) == EMBEDDING_DIMENSIONS for vector in vectors)


async def test_the_vectors_come_back_in_the_order_the_chunks_went_in() -> None:
    first, second = await embed_all(["alpha", "beta"], FakeProvider())
    [alpha_on_its_own] = await embed_all(["alpha"], FakeProvider())

    assert first == alpha_on_its_own
    assert second != alpha_on_its_own


async def test_chunks_are_embedded_in_batches_rather_than_one_call_each() -> None:
    provider = CountingProvider()
    chunks = [f"chunk {index}" for index in range(EMBEDDING_BATCH_SIZE * 2 + 3)]

    await embed_all(chunks, provider)

    assert provider.batches == [EMBEDDING_BATCH_SIZE, EMBEDDING_BATCH_SIZE, 3]


async def test_a_single_full_batch_is_one_call() -> None:
    provider = CountingProvider()

    await embed_all([f"chunk {index}" for index in range(EMBEDDING_BATCH_SIZE)], provider)

    assert provider.batches == [EMBEDDING_BATCH_SIZE]


async def test_a_provider_that_answers_with_too_few_vectors_fails_loudly() -> None:
    with pytest.raises(LLMTransportError) as refused:
        await embed_all(["one", "two", "three"], ShortChangingProvider())

    assert "3" in str(refused.value)


async def test_a_vector_of_the_wrong_size_fails_loudly() -> None:
    class TruncatingProvider(FakeProvider):
        async def embed(self, texts: Sequence[str]) -> list[list[float]]:
            return [[0.1] * 5 for _ in texts]

    with pytest.raises(LLMTransportError) as refused:
        await embed_all(["one"], TruncatingProvider())

    assert str(EMBEDDING_DIMENSIONS) in str(refused.value)


async def test_unused_parts_of_the_protocol_are_untouched() -> None:
    """Embedding uses `embed` only; nothing here should ever ask a model to write."""
    provider = CountingProvider()

    await embed_all(["one"], provider)

    assert all(call.texts for call in provider.calls)
    assert not any(call.messages or call.tools for call in provider.calls)


def test_a_batch_is_small_enough_for_a_provider_to_accept() -> None:
    # Gemini's batch embedding endpoint and Ollama's /api/embed both take a list; the limit is
    # how much work one call may be, because one call has one deadline.
    assert 1 <= EMBEDDING_BATCH_SIZE <= 100
