"""Tiny PDF files, built here, for the tests that read PDFs.

Written out as bytes rather than produced with pypdf's writer: the test then owns a file it can
explain line by line, nothing depends on a private method of the library under test, and the
bytes really do start with `%PDF-`, which is what the backend checks before it stores anything.
"""


def pdf_of(*pages: str) -> bytes:
    """A valid one-font PDF with one page per string, each drawing that string.

    Only ASCII, and only this one font: enough for pypdf to find text where there is text, which
    is all these tests ask of it.
    """
    objects: list[bytes] = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"",  # filled in below, once the page object numbers are known
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    page_numbers = [4 + index * 2 for index in range(len(pages))]
    kids = b" ".join(b"%d 0 R" % number for number in page_numbers)
    objects[1] = b"<< /Type /Pages /Kids [" + kids + b"] /Count %d >>" % len(pages)
    for index, text in enumerate(pages):
        drawing = b"BT /F1 12 Tf 20 700 Td (" + text.encode("ascii") + b") Tj ET\n"
        objects.append(
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
            b"/Resources << /Font << /F1 3 0 R >> >> /Contents %d 0 R >>"
            % (page_numbers[index] + 1)
        )
        objects.append(b"<< /Length %d >>\nstream\n" % len(drawing) + drawing + b"endstream")
    return _assembled(objects)


def pdf_with_no_text(pages: int = 1) -> bytes:
    """A PDF whose pages draw nothing - what a scanned document looks like once the image is
    taken out of it: pages, boxes, no text."""
    objects: list[bytes] = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"",  # filled in below, once the page object numbers are known
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    page_numbers = [4 + index * 2 for index in range(pages)]
    kids = b" ".join(b"%d 0 R" % number for number in page_numbers)
    objects[1] = b"<< /Type /Pages /Kids [" + kids + b"] /Count %d >>" % pages
    for index in range(pages):
        objects.append(
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
            b"/Resources << >> /Contents %d 0 R >>" % (page_numbers[index] + 1)
        )
        objects.append(b"<< /Length 0 >>\nstream\n\nendstream")
    return _assembled(objects)


def _assembled(objects: list[bytes]) -> bytes:
    """The objects, numbered from 1, with a cross-reference table that really does point at them."""
    file = bytearray(b"%PDF-1.4\n")
    offsets: list[int] = []
    for number, body in enumerate(objects, start=1):
        offsets.append(len(file))
        file += b"%d 0 obj\n" % number + body + b"\nendobj\n"
    table = len(file)
    file += b"xref\n0 %d\n" % (len(objects) + 1)
    file += b"0000000000 65535 f \n"
    for offset in offsets:
        file += b"%010d 00000 n \n" % offset
    file += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (
        len(objects) + 1,
        table,
    )
    return bytes(file)
