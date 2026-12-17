"""Turning a document's chunks into the vectors that get stored and searched.

Two things are worth saying about why this is a module of its own rather than a line inside the
ingest route.

**Batches.** A document is tens or hundreds of chunks, and a provider's embedding API takes a list.
One call per chunk would be one round trip per chunk - a hundred of them for one handbook - and
one row in `ai.llm_calls` each, which turns a single upload into a hundred entries nobody can
read. One call for all of them has the opposite problem: it is a single piece of work with a
single ten-second deadline, so a document that is one chunk too big fails entirely. Batches of
:data:`EMBEDDING_BATCH_SIZE` keep each call inside its deadline and leave the number of recorded
calls proportional to the work.

**Position is the only link between a chunk and its vector.** Nothing in a provider's answer says
which text a vector belongs to; they come back in order. Across several batches that is a
promise this module makes by stitching the answers together in order, so the one thing it checks
for itself is that each batch gave back exactly as many vectors as it was given texts. A batch
that came back one short would otherwise file every later chunk's embedding under its neighbour,
and the only symptom would be a knowledge base that answers questions with almost the right
passage.
"""

import logging
from collections.abc import Sequence
from typing import Final

from app.llm.base import EMBEDDING_DIMENSIONS, LLMProvider, LLMTransportError

logger = logging.getLogger(__name__)

#: How many chunks go into one call to the provider.
#:
#: Thirty-two chunks is about 38 KB of text, which both providers answer well inside the
#: ten-second embedding deadline, and well under the hundred-item limit Gemini's batch endpoint
#: documents. Smaller than it has to be on purpose: the cost of a batch that fails is the batch,
#: and a provider that rate-limits is kinder to a stream of moderate requests than to one huge one.
EMBEDDING_BATCH_SIZE: Final[int] = 32


async def embed_all(texts: Sequence[str], provider: LLMProvider) -> list[list[float]]:
    """A vector for every text, in the same order, in batches.

    :param provider: already bound to the `embed` feature, so every batch writes its own row to
        `ai.llm_calls` and every batch is held to the embedding deadline.
    :raises LLMError: the provider failed, timed out, or answered with something that is not a set
        of embeddings. Nothing is repaired here: a vector that is not
        :data:`~app.llm.base.EMBEDDING_DIMENSIONS` numbers long has already been refused by
        `fit_to_dimensions`, and padding one to fit would store numbers that mean something else.
    """
    vectors: list[list[float]] = []
    for start in range(0, len(texts), EMBEDDING_BATCH_SIZE):
        batch = texts[start : start + EMBEDDING_BATCH_SIZE]
        answered = await provider.embed(batch)
        _as_many_as_were_asked_for(answered, batch, start)
        vectors.extend(answered)
    if vectors:
        logger.info(
            "Embedded %d chunks in %d batches with %s.",
            len(vectors),
            (len(vectors) + EMBEDDING_BATCH_SIZE - 1) // EMBEDDING_BATCH_SIZE,
            provider.embedding_model,
        )
    return vectors


def _as_many_as_were_asked_for(
    answered: Sequence[Sequence[float]], asked: Sequence[str], start: int
) -> None:
    """Check the one promise this module depends on and cannot see broken any other way.

    The provider has already checked that each vector it returns is the right size (that is
    `fit_to_dimensions`, in one place, for all three providers). The count is not its business:
    it is this module that lines batch after batch up into one list, so it is this module that
    has to know a batch came back short. The size is checked too, as the last code to touch the
    numbers before the database does - an assertion that the promise was kept, not a second
    implementation of it.
    """
    if len(answered) != len(asked):
        raise LLMTransportError(
            f"the provider was given {len(asked)} chunks to embed and answered with "
            f"{len(answered)} vectors"
        )
    for offset, vector in enumerate(answered):
        if len(vector) != EMBEDDING_DIMENSIONS:
            raise LLMTransportError(
                f"the provider answered chunk {start + offset} with {len(vector)} numbers, "
                f"and this service stores {EMBEDDING_DIMENSIONS}"
            )
