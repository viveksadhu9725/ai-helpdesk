"""What splitting a document into chunks has to get right.

The chunker is the one piece of this task that is pure logic: text in, text out, no model, no
database. So it is also the one piece that can be held to a complete set of rules, and the rule
that matters most is the one that is easy to lose - that the chunks together are still the
document. A chunker that drops a paragraph produces a knowledge base that answers confidently
about everything except the paragraph it lost, and nothing downstream can notice.
"""

from itertools import pairwise

import pytest

from app.services.chunking import MAX_CHUNK_CHARACTERS, OVERLAP_CHARACTERS, chunk


def reassembled(text: str) -> str:
    """The document put back together from its chunks, with each overlap counted once.

    This is the inverse of chunking, and it only works because a chunk is a slice of the
    document: chunk ``i + 1`` starts at ``start`` and the part of it that is new begins where
    chunk ``i`` ended. If that were not true there would be no honest way to ask whether
    anything was lost.
    """
    chunks = chunk(text)
    if not chunks:
        return ""
    rebuilt = chunks[0].text
    for previous, current in pairwise(chunks):
        rebuilt += current.text[previous.end - current.start :]
    return rebuilt


def test_a_document_shorter_than_one_chunk_is_one_chunk() -> None:
    text = "The hostel gate closes at 22:30."

    assert [piece.text for piece in chunk(text)] == [text]


def test_a_document_with_nothing_in_it_has_no_chunks() -> None:
    assert chunk("") == []
    assert chunk("   \n\n  \t ") == []


def test_a_document_is_split_at_a_paragraph_break_when_there_is_one() -> None:
    first = "A. " * 300  # 900 characters, so a paragraph break lands inside the window
    second = "B. " * 300
    text = f"{first.strip()}\n\n{second.strip()}"

    chunks = chunk(text)

    assert len(chunks) > 1
    # Cut at the paragraph break rather than at 1200 characters, which is where a chunker that
    # ignored the break would have cut - well inside the second paragraph.
    assert chunks[0].text.endswith("A.")
    assert "B." not in chunks[0].text
    assert "B." in chunks[1].text


def test_a_document_with_no_paragraph_breaks_is_still_split_at_sentences() -> None:
    text = "Fees are due on the fifth of the month. " * 100

    chunks = chunk(text)

    assert len(chunks) > 1
    for piece in chunks:
        assert piece.text.rstrip().endswith(".")


def test_an_unbroken_run_with_no_spaces_is_still_split() -> None:
    text = "x" * 5000

    chunks = chunk(text)

    assert len(chunks) >= 5
    assert all(len(piece.text) <= MAX_CHUNK_CHARACTERS for piece in chunks)
    assert reassembled(text) == text


@pytest.mark.parametrize(
    "length", [MAX_CHUNK_CHARACTERS - 1, MAX_CHUNK_CHARACTERS, MAX_CHUNK_CHARACTERS + 1]
)
def test_a_document_of_exactly_one_chunk_is_not_split_and_one_more_character_is(
    length: int,
) -> None:
    text = "y" * length

    chunks = chunk(text)

    assert len(chunks) == (1 if length <= MAX_CHUNK_CHARACTERS else 2)
    assert reassembled(text) == text


def test_consecutive_chunks_really_do_overlap() -> None:
    text = "Scholarship forms close on the last working day of August. " * 60

    chunks = chunk(text)

    assert len(chunks) > 1
    for previous, current in pairwise(chunks):
        assert current.start < previous.end, "the next chunk has to begin inside this one"
        shared = text[current.start : previous.end]
        assert shared, "the shared part cannot be empty"
        assert previous.text.endswith(shared)
        assert current.text.startswith(shared)


def test_the_overlap_is_about_the_size_it_is_meant_to_be() -> None:
    text = "z" * 5000

    chunks = chunk(text)

    for previous, current in pairwise(chunks):
        assert previous.end - current.start == OVERLAP_CHARACTERS


@pytest.mark.parametrize(
    "text",
    [
        "short",
        "x" * 5000,
        "Fees are due on the fifth. " * 200,
        "para one\n\npara two\n\n" + "sentence here. " * 300,
        ("a" * 1500 + "\n\n") * 4,
        "word " * 2000,
    ],
    ids=["short", "unbroken", "sentences", "paragraphs", "long-paragraphs", "words"],
)
def test_no_content_is_lost(text: str) -> None:
    assert reassembled(text) == text


@pytest.mark.parametrize(
    "text",
    [
        "x" * 5000,
        "Fees are due on the fifth. " * 200,
        "word " * 2000,
        ("a" * 1500 + "\n\n") * 4,
    ],
    ids=["unbroken", "sentences", "words", "long-paragraphs"],
)
def test_no_chunk_is_longer_than_the_maximum(text: str) -> None:
    assert all(len(piece.text) <= MAX_CHUNK_CHARACTERS for piece in chunk(text))


@pytest.mark.parametrize(
    "text",
    ["x" * 5000, "Fees are due on the fifth. " * 200, "word " * 2000],
    ids=["unbroken", "sentences", "words"],
)
def test_no_chunk_is_blank(text: str) -> None:
    assert all(piece.text.strip() for piece in chunk(text))


def test_a_chunk_is_a_slice_of_the_document() -> None:
    text = "Refunds are considered within fourteen days. " * 80

    for piece in chunk(text):
        assert text[piece.start : piece.end] == piece.text
