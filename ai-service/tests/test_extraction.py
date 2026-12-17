"""Turning an uploaded file into the text that gets indexed.

The rule that shapes most of these tests: a document this service cannot read must say so. The
tempting failure is the quiet one - a scanned PDF has pages, a page count and no text, so it is
easy to extract nothing from it, chunk the nothing, store no chunks and report success. The
admin would then have a knowledge base that says it holds the refund policy and answers nothing
about refunds.
"""

import pytest

from app.services import extraction
from app.services.extraction import (
    MARKDOWN,
    MAX_DOCUMENT_CHARACTERS,
    PDF,
    PLAIN_TEXT,
    DocumentError,
    extract,
    normalised,
)
from pdfs import pdf_of, pdf_with_no_text


def test_a_markdown_file_is_its_own_text() -> None:
    text = "# Fees\n\nFees are due on the fifth of the month."

    assert extract(text.encode("utf-8"), MARKDOWN) == text


def test_text_outside_ascii_survives() -> None:
    text = "The fee is ₹12,500 — payable by UPI."

    assert extract(text.encode("utf-8"), PLAIN_TEXT) == text


def test_a_byte_order_mark_is_not_part_of_the_document() -> None:
    # encode("utf-8-sig") writes the mark itself; the document is just the word.
    assert extract("Fees".encode("utf-8-sig"), PLAIN_TEXT) == "Fees"


def test_bytes_that_are_not_utf_8_are_refused_with_a_readable_message() -> None:
    with pytest.raises(DocumentError) as refused:
        # An en dash, which cp1252 writes as one byte that is not valid UTF-8.
        extract("Fees – payable".encode("cp1252"), PLAIN_TEXT)  # noqa: RUF001

    assert refused.value.code == DocumentError.UNREADABLE
    assert "UTF-8" in refused.value.detail


def test_a_text_file_with_nothing_in_it_is_refused() -> None:
    with pytest.raises(DocumentError) as refused:
        extract(b"   \r\n  \n ", PLAIN_TEXT)

    assert refused.value.code == DocumentError.UNREADABLE


def test_a_pdf_gives_up_the_text_of_every_page() -> None:
    document = pdf_of("Fees are due on the fifth.", "Refunds take fourteen days.")

    assert extract(document, PDF) == "Fees are due on the fifth.\n\nRefunds take fourteen days."


def test_a_pdf_with_no_text_in_it_is_refused_and_says_why() -> None:
    with pytest.raises(DocumentError) as refused:
        extract(pdf_with_no_text(pages=3), PDF)

    assert refused.value.code == DocumentError.UNREADABLE
    assert "scan" in refused.value.detail.lower()


def test_something_that_is_not_a_pdf_at_all_is_refused() -> None:
    with pytest.raises(DocumentError) as refused:
        extract(b"This is a text file that somebody renamed.", PDF)

    assert refused.value.code == DocumentError.UNREADABLE


def test_a_content_type_this_service_does_not_read_is_refused() -> None:
    with pytest.raises(DocumentError) as refused:
        extract(
            b"PK\x03\x04", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )

    assert refused.value.code == DocumentError.UNSUPPORTED


def test_a_document_with_more_text_than_this_service_indexes_is_refused() -> None:
    too_much = "Fees are due on the fifth. " * (MAX_DOCUMENT_CHARACTERS // 20)

    with pytest.raises(DocumentError) as refused:
        extract(too_much.encode("utf-8"), PLAIN_TEXT)

    assert refused.value.code == DocumentError.TOO_LARGE
    assert f"{MAX_DOCUMENT_CHARACTERS:,}" in refused.value.detail


def test_a_document_of_exactly_the_limit_is_accepted() -> None:
    allowed = "f" * MAX_DOCUMENT_CHARACTERS

    assert len(extract(allowed.encode("utf-8"), PLAIN_TEXT)) == MAX_DOCUMENT_CHARACTERS


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("Fees    are\t\tdue", "Fees are due"),
        ("Fees are due\r\nevery month", "Fees are due\nevery month"),
        ("One\n\n\n\n\nTwo", "One\n\nTwo"),
        ("Trailing spaces   \nnext line", "Trailing spaces\nnext line"),
        ("  Surrounded by blank lines\n\n  ", "Surrounded by blank lines"),
        ("A page break\x0cand the next page", "A page break and the next page"),
        ("Non breaking space", "Non breaking space"),  # noqa: RUF001 - deliberate
    ],
    ids=["runs", "crlf", "blank-lines", "trailing", "surrounding", "form-feed", "nbsp"],
)
def test_whitespace_is_normalised(raw: str, expected: str) -> None:
    assert normalised(raw) == expected


def test_a_paragraph_break_survives_normalising() -> None:
    """The chunker cuts at paragraph breaks, so normalising must not take them away."""
    assert normalised("First thought.\n\nSecond thought.") == "First thought.\n\nSecond thought."


def test_a_pdf_with_a_page_that_cannot_be_read_fails_instead_of_losing_it() -> None:
    """The quiet failure worth refusing.

    Skipping the page would index the document as a success with a hole in it, and nothing
    downstream could tell: the chunks look fine, the count looks fine, and the answer that should
    have come from that page simply never comes.
    """

    class OnePageWillNotOpen:
        """Stands in for a reader whose second page raises, which is what a damaged PDF does."""

        def __init__(self) -> None:
            self.pages = [_APageOfText("Fees are due by the tenth."), _APageThatRaises()]

    with pytest.raises(DocumentError) as refused:
        extraction._text_of_the_pages(OnePageWillNotOpen(), 2)  # type: ignore[arg-type]

    assert refused.value.code == DocumentError.UNREADABLE
    assert "Page 2" in refused.value.detail


class _APageOfText:
    def __init__(self, text: str) -> None:
        self._text = text

    def extract_text(self) -> str:
        return self._text


class _APageThatRaises:
    def extract_text(self) -> str:
        raise ValueError("object 14 0 R is not a stream")
