"""Turning an uploaded file into the text that will be indexed.

One rule runs through the whole module: **a document this service cannot read says so.** The
tempting failure here is the quiet one. A scanned PDF is a perfectly valid file - it has pages, a
page count, fonts sometimes - and it contains no text at all, because its pages are photographs.
Extract nothing from it, chunk the nothing, store no chunks, report success, and the admin now has
a knowledge base that lists the refund policy and knows nothing about refunds. Nobody downstream
can tell that from a policy that genuinely says little.

So every way a file can turn out to be unusable raises :class:`DocumentError` with a sentence
written for the admin who uploaded it, and the backend stores that sentence on the document.
"""

import logging
import re
from io import BytesIO
from typing import Final

from pypdf import PdfReader

logger = logging.getLogger(__name__)

#: The content types this service reads. The backend checks the same three before it stores
#: anything, so a file that gets here has already been looked at once; it is checked again because
#: a service that trusts its caller's word about a file format has no way to notice when the two
#: lists drift apart.
PDF: Final[str] = "application/pdf"
PLAIN_TEXT: Final[str] = "text/plain"
MARKDOWN: Final[str] = "text/markdown"

#: Every PDF begins with these bytes. A browser's content type is a hint - it comes from the
#: file's extension on somebody's laptop - and this is evidence.
PDF_MAGIC: Final[bytes] = b"%PDF-"

#: The most text this service will index from one document.
#:
#: Not an arbitrary round number: it is what the ingest deadline can pay for. A chunk moves
#: through a document by at least 400 characters, so this is at most 250 chunks, which is eight
#: batches of embeddings, each bounded by the ten-second embedding deadline.
#: :mod:`app.services.ingest` does that arithmetic from this number and a test holds the two
#: together, so lifting this cap without lifting the deadline fails the build rather than
#: producing uploads that quietly time out.
#:
#: In practice it is about fifty pages of a policy document - the knowledge base this was written
#: for holds eight documents of three thousand characters each. A manual longer than this is
#: better uploaded as its sections anyway: retrieval that cites "the hostel rules" is more use to
#: an agent than one that cites page 180 of "staff handbook".
MAX_DOCUMENT_CHARACTERS: Final[int] = 100_000

#: Runs of whitespace that are not line breaks: spaces, tabs, the form feed PDF extraction puts
#: between pages, the non-breaking spaces a word processor leaves behind.
_HORIZONTAL_WHITESPACE: Final[re.Pattern[str]] = re.compile(r"[^\S\n]+")
_SPACES_AROUND_A_BREAK: Final[re.Pattern[str]] = re.compile(r" *\n *")
_BLANK_LINES: Final[re.Pattern[str]] = re.compile(r"\n{3,}")


class DocumentError(Exception):
    """An uploaded file that cannot be indexed, and the reason in a sentence.

    The reason is for the admin who uploaded the file, so it says what to do about it where there
    is anything to do - run a scan through OCR, save a text file as UTF-8 - and never names a
    library or a Python type.

    What HTTP status each code becomes is not decided here. This is a service error about a
    document; :data:`app.errors.STATUS_FOR_A_DOCUMENT_ERROR` turns it into a status, so the
    services stay free of the web layer's vocabulary.
    """

    #: The file cannot be turned into text at all.
    UNREADABLE: Final[str] = "DOCUMENT_UNREADABLE"
    #: It can, and there is more of it than this service indexes.
    TOO_LARGE: Final[str] = "DOCUMENT_TOO_LARGE"
    #: This service does not read that kind of file.
    UNSUPPORTED: Final[str] = "UNSUPPORTED_CONTENT_TYPE"
    #: The file itself is bigger than this service accepts, whatever is inside it. Raised by
    #: :mod:`app.services.ingest`, which is where the byte limit lives; it is listed here so that
    #: every reason a document is refused has its name in one place.
    UPLOAD_TOO_LARGE: Final[str] = "UPLOAD_TOO_LARGE"

    def __init__(self, code: str, detail: str) -> None:
        super().__init__(detail)
        #: One of the three above. Answered as the `code` of the error body, so the backend can
        #: tell "there is nothing in this file" from "there is too much".
        self.code = code
        #: The sentence shown to the admin.
        self.detail = detail


def extract(data: bytes, content_type: str) -> str:
    """The text of one uploaded file, normalised and ready to be chunked.

    :param data: the file exactly as it was uploaded.
    :param content_type: one of :data:`PDF`, :data:`PLAIN_TEXT` or :data:`MARKDOWN`.
    :raises DocumentError: the type is not one of those three, the bytes cannot be read, there is
        no text in them, or there is more text than :data:`MAX_DOCUMENT_CHARACTERS`.
    """
    if content_type == PDF:
        text = _text_of_a_pdf(data)
    elif content_type in {PLAIN_TEXT, MARKDOWN}:
        text = _decoded(data)
    else:
        raise DocumentError(
            DocumentError.UNSUPPORTED,
            f"This service indexes PDF, plain text and Markdown files. "
            f"It was sent a {content_type} file.",
        )
    text = normalised(text)
    if not text:
        raise DocumentError(DocumentError.UNREADABLE, _nothing_in_it(content_type))
    _no_more_than_the_limit(len(text))
    # The length and the kind, never the text: a knowledge-base document is an institute's own
    # policy, and the log of a service is not where it should end up.
    logger.info("Extracted %d characters from a %s document.", len(text), content_type)
    return text


def normalised(text: str) -> str:
    """The same text with its whitespace tidied, and its paragraph breaks kept.

    Kept on purpose: :mod:`app.services.chunking` cuts at paragraph breaks, so collapsing every
    run of whitespace into one space - the obvious thing to do - would take away the only
    structure the chunker has to work with. What goes is everything that carries no meaning:
    runs of spaces, the line breaks PDF extraction puts mid-sentence at the edge of a page,
    trailing spaces, and any stack of blank lines deeper than one.
    """
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    text = _HORIZONTAL_WHITESPACE.sub(" ", text)
    text = _SPACES_AROUND_A_BREAK.sub("\n", text)
    text = _BLANK_LINES.sub("\n\n", text)
    return text.strip()


def _decoded(data: bytes) -> str:
    """A text file as text. UTF-8 only, and a byte-order mark is not part of the document.

    Strictly UTF-8, rather than guessing: a guess that comes out wrong puts mojibake into the
    knowledge base, where it is embedded, stored, and eventually quoted back to a customer as
    policy. "Save it as UTF-8" is something an admin can actually do.
    """
    try:
        return data.decode("utf-8-sig")
    except UnicodeDecodeError as error:
        raise DocumentError(
            DocumentError.UNREADABLE,
            "This file is not valid UTF-8 text. Open it in a text editor and save it again "
            "with UTF-8 encoding.",
        ) from error


def _text_of_a_pdf(data: bytes) -> str:
    """The text of every page, with a blank line between pages.

    A blank line, because that is what :mod:`app.services.chunking` reads as a paragraph break:
    the end of a page is at least as good a place to cut as any inside it.
    """
    if not data.startswith(PDF_MAGIC):
        raise DocumentError(
            DocumentError.UNREADABLE,
            "This file does not begin like a PDF. Check that the right file was chosen, and that "
            "it was not renamed from something else.",
        )
    try:
        reader = PdfReader(BytesIO(data))
        if reader.is_encrypted:
            # An owner password alone still lets the text be read, and that is a normal thing for
            # a policy document to carry: it stops editing, not reading. A user password does not,
            # and nobody here has it.
            reader.decrypt("")
        pages = len(reader.pages)
    except Exception as error:
        # Every failure pypdf has means one thing to the admin - this file cannot be read - and
        # its own message names offsets and object numbers. The real one goes to the log.
        logger.warning("A PDF could not be read (%s: %s)", type(error).__name__, error)
        logger.debug("Where the PDF could not be read", exc_info=True)
        raise DocumentError(
            DocumentError.UNREADABLE,
            "This PDF could not be read. It may be damaged, or protected with a password.",
        ) from error
    return _text_of_the_pages(reader, pages)


def _text_of_the_pages(reader: PdfReader, pages: int) -> str:
    """Page by page, stopping as soon as there is already too much.

    Stopping early matters: the limit is about how much work ingesting one document may be, and
    reading 2,000 pages to then refuse them is exactly the work it is there to avoid.

    A page that cannot be read **fails the whole document**, rather than being skipped with a
    warning. Skipping it is the tempting option and the wrong one: the document would be indexed
    as a success with a hole in it, and a knowledge base that is confident about everything except
    the page it lost is worse than one that says it could not read the file. Nothing downstream
    could notice - the chunks look fine, the count looks fine, and the answer that should have
    come from page 7 simply never comes. The admin is told which page, so they can look at it.
    """
    found: list[str] = []
    so_far = 0
    for number in range(pages):
        try:
            text = reader.pages[number].extract_text() or ""
        except Exception as error:
            logger.warning(
                "Page %d of a PDF could not be read (%s: %s)",
                number + 1,
                type(error).__name__,
                error,
            )
            logger.debug("Where the page could not be read", exc_info=True)
            raise DocumentError(
                DocumentError.UNREADABLE,
                f"Page {number + 1} of this PDF could not be read, so the document would be "
                f"indexed with that page missing. Check the file, or upload the pages that do "
                f"open as a document of their own.",
            ) from error
        found.append(text)
        so_far += len(text)
        if so_far > MAX_DOCUMENT_CHARACTERS:
            _no_more_than_the_limit(so_far)
    return "\n\n".join(found)


def _no_more_than_the_limit(characters: int) -> None:
    if characters > MAX_DOCUMENT_CHARACTERS:
        raise DocumentError(
            DocumentError.TOO_LARGE,
            f"This document holds more than the {MAX_DOCUMENT_CHARACTERS:,} characters of text "
            f"this service indexes from one file. Split it into sections and upload those.",
        )


def _nothing_in_it(content_type: str) -> str:
    if content_type == PDF:
        return (
            "No text could be found in this PDF. A PDF made by scanning paper holds pictures of "
            "pages rather than text, and has to be run through OCR before it can be indexed."
        )
    return "This file holds no text."
