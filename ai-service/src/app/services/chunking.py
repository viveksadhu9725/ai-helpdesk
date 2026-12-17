"""Cutting a document into the pieces that get embedded and searched.

A chunk has two jobs that pull against each other. It has to be small enough that its embedding
means something - a single vector for a whole handbook points at nothing in particular - and
large enough that the sentence an agent needs is not cut in half between two of them. The
answer here is the usual one: about 1200 characters, with the last 200 of each chunk repeated at
the start of the next, so a passage that straddles a cut is whole in one of the two.

Three rules shape the code, and the last is the one worth guarding:

#. **Cut where the text already breaks.** A paragraph break first, then the end of a sentence,
   and only a blind cut at the limit if the text offers neither. A chunk that starts mid-word
   reads like noise to a model and to the agent who is shown it as a citation.
#. **Never exceed the limit.** Whatever the text looks like, no chunk is longer than
   :data:`MAX_CHUNK_CHARACTERS` - a provider refuses what is too long, and a document that could
   not be indexed because one paragraph was enormous would be a strange thing to explain.
#. **Lose nothing.** Every chunk is a *slice* of the document, and consecutive slices touch or
   overlap: chunk ``i + 1`` begins at or before the point where chunk ``i`` ended. So the
   document can be put back together from its chunks, and the tests do exactly that. This is the
   rule that cannot be checked by reading the output: a chunker that dropped a paragraph would
   produce a knowledge base that is confident about everything except what it lost, and nothing
   downstream could notice.

The text is expected to be normalised already (see :mod:`app.services.extraction`): single
spaces, single newlines inside a paragraph, and at most one blank line between paragraphs. That
is what makes a paragraph break something to look for, and what makes a chunk of pure whitespace
impossible.
"""

import re
from typing import Final, NamedTuple

#: How long a chunk may be. Roughly 300 tokens of English, which is small enough for one
#: embedding to be about one subject and large enough to hold a clause of a policy with the
#: sentence that qualifies it.
MAX_CHUNK_CHARACTERS: Final[int] = 1200

#: How much of the end of one chunk is repeated at the start of the next. A sixth of a chunk:
#: enough for a sentence and the one before it, so a passage cut in two is whole in the second
#: piece, and not so much that the index is mostly duplicates.
OVERLAP_CHARACTERS: Final[int] = 200

#: The earliest point at which a boundary may be taken. Without it, a text whose first paragraph
#: break is two characters in would produce a two-character chunk - and, worse, a chunk shorter
#: than the overlap, which is where the next one starts: the loop would stop moving forward. Half
#: the maximum keeps every boundary-cut chunk comfortably longer than the overlap.
MIN_CHUNK_CHARACTERS: Final[int] = MAX_CHUNK_CHARACTERS // 2

#: What separates two paragraphs in normalised text.
PARAGRAPH_BREAK: Final[str] = "\n\n"

#: The end of a sentence: a full stop, question mark or exclamation mark, any closing quotes or
#: brackets that belong with it, and whitespace after it. The whitespace is a lookahead, so the
#: cut lands straight after the punctuation and the space that follows begins the next chunk -
#: which is why a chunk ending at a sentence ends with the full stop rather than with a space.
SENTENCE_END: Final[re.Pattern[str]] = re.compile(r"[.!?][\"')\]]*(?=\s)")


class Chunk(NamedTuple):
    """One piece of a document, and where in the document it came from.

    The offsets are not stored anywhere - `ai.kb_chunks` holds the text and the index - but they
    are what makes the "lose nothing" rule above a fact that can be checked rather than a hope.
    Without them, asking whether the chunks still add up to the document means guessing where
    each overlap began.
    """

    #: Exactly ``document[start:end]``.
    text: str
    #: Where this chunk begins in the document, counted in characters.
    start: int
    #: Where it ends, exclusive.
    end: int


def chunk(text: str) -> list[Chunk]:
    """Split a normalised document into overlapping chunks, in order.

    :param text: the whole document, already normalised. A document that is empty or nothing but
        whitespace gives no chunks at all, which is how a caller tells "there was nothing to
        index" from "something went wrong".
    """
    if not text.strip():
        return []
    chunks: list[Chunk] = []
    start = 0
    while start < len(text):
        limit = min(start + MAX_CHUNK_CHARACTERS, len(text))
        # The rest of the document fits, so there is nothing left to look for a boundary in.
        end = limit if limit == len(text) else _boundary_before(text, start, limit)
        chunks.append(Chunk(text=text[start:end], start=start, end=end))
        if end >= len(text):
            break
        # The next chunk begins inside this one. It moves forward because every chunk is longer
        # than the overlap: a boundary cut is at least MIN_CHUNK_CHARACTERS long and a blind one
        # is the full MAX_CHUNK_CHARACTERS.
        start = end - OVERLAP_CHARACTERS
    return chunks


def _boundary_before(text: str, start: int, limit: int) -> int:
    """Where to cut a chunk that begins at `start` and may not reach past `limit`.

    A paragraph break is preferred to the end of a sentence, and either to cutting at the limit,
    because the break is where the author already decided one thought ended. Only the window
    between :data:`MIN_CHUNK_CHARACTERS` and the limit is searched: a boundary before that would
    make a chunk too short to be worth embedding.
    """
    earliest = start + MIN_CHUNK_CHARACTERS
    paragraph = text.rfind(PARAGRAPH_BREAK, earliest, limit)
    if paragraph != -1:
        # The break itself goes to the next chunk, so this one ends on the last word of the
        # paragraph rather than on two newlines.
        return paragraph
    sentences = list(SENTENCE_END.finditer(text, earliest, limit))
    if sentences:
        return sentences[-1].end()
    # Nothing to cut at: one long word, a table, a language this pattern knows nothing about.
    # Cutting at the limit keeps the promise about length, which is the one that cannot bend.
    return limit
