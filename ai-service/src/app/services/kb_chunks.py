"""Where a document's chunks live, and the one rule about writing them.

**A document's chunks are replaced all at once or not at all.** Indexing the same document again -
which is what a reindex is, and what the demo seeder does on every start - means deleting the rows
that are there and writing new ones. Done in two steps, a failure between them leaves a document
that says it is indexed and has nothing to search, and the only way back is to notice and reindex
it. Done in one transaction, a failure leaves exactly what was there before.

The embedding work deliberately happens *before* this module is called, not inside the
transaction. A hundred chunks is several calls to a provider and over a minute in the worst case,
and holding a database transaction open across them would keep a connection and a row lock for
the whole of it, for no benefit: nothing between the two is written, so there is nothing to roll
back. The transaction here is short, and by the time it opens every vector is already in hand.
"""

import logging
from collections.abc import Sequence
from typing import Protocol

from pgvector import Vector
from psycopg_pool import AsyncConnectionPool
from pydantic import BaseModel, ConfigDict, Field

logger = logging.getLogger(__name__)


class NewChunk(BaseModel):
    """One chunk, ready to be written: where it came in the document, its text, its embedding."""

    model_config = ConfigDict(frozen=True)

    #: 0, 1, 2 ... in the order the document was cut. Part of what a citation points at, so it is
    #: carried rather than left to the order of a list.
    index: int = Field(ge=0)
    content: str
    #: Exactly `EMBEDDING_DIMENSIONS` numbers; a tuple, because a frozen model holding a list
    #: would still let its contents be changed.
    embedding: tuple[float, ...]


class ChunkStore(Protocol):
    """Somewhere chunks can be kept. The database in a deployment, a dictionary in a test."""

    async def replace(
        self, document_id: int, chunks: Sequence[NewChunk], embedding_model: str
    ) -> None: ...

    async def delete(self, document_id: int) -> int: ...


class DatabaseChunkStore:
    """Writes to `ai.kb_chunks`, which the backend's Flyway migration V17 creates."""

    #: Named parameters rather than positional, so a column added later cannot shift the values
    #: along without anybody noticing.
    _DELETE = "DELETE FROM ai.kb_chunks WHERE document_id = %(document_id)s"

    _INSERT = """
        INSERT INTO ai.kb_chunks (document_id, chunk_index, content, embedding, embedding_model)
        VALUES (%(document_id)s, %(chunk_index)s, %(content)s, %(embedding)s, %(embedding_model)s)
    """

    def __init__(self, pool: AsyncConnectionPool) -> None:
        self._pool = pool

    async def replace(
        self, document_id: int, chunks: Sequence[NewChunk], embedding_model: str
    ) -> None:
        """Make these the document's chunks, in one transaction.

        :param embedding_model: the model that produced every one of these vectors, as the
            provider named it. Stored on each row, because embeddings from two models are not
            comparable and a search that quietly mixes them returns nonsense that looks like
            bad luck.
        """
        async with self._pool.connection() as connection, connection.transaction():
            await connection.execute(self._DELETE, {"document_id": document_id})
            if chunks:
                async with connection.cursor() as cursor:
                    await cursor.executemany(
                        self._INSERT,
                        [
                            {
                                "document_id": document_id,
                                "chunk_index": chunk.index,
                                "content": chunk.content,
                                # pgvector's psycopg adapter is registered on every connection
                                # this pool hands out (see app.db.prepare_connection), so the
                                # value goes as a vector rather than as text to be parsed.
                                "embedding": Vector(list(chunk.embedding)),
                                "embedding_model": embedding_model,
                            }
                            for chunk in chunks
                        ],
                    )
        logger.info("Stored %d chunks for document %d.", len(chunks), document_id)

    async def delete(self, document_id: int) -> int:
        """Remove a document's chunks and say how many there were.

        Deleting a document from `public.kb_documents` already removes them - the foreign key
        cascades, and that is the authoritative way it happens (V17 says so). This exists because
        the AI service owns the `ai` schema and should be able to clear it without the backend,
        and it is what makes "the chunks are gone" something a test can ask for directly.
        """
        async with self._pool.connection() as connection:
            result = await connection.execute(self._DELETE, {"document_id": document_id})
        logger.info("Deleted %d chunks of document %d.", result.rowcount, document_id)
        return result.rowcount
