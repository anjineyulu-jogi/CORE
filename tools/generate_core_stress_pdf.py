"""Build core_stress_massive.pdf: 100 pages, each with its own heading and sentences.

Page 42 also carries a multi-row shelf table. Page 1 and page 100 use fixed
paragraphs that do not repeat each other or the generated slip notes.

Usage:
    python tools/generate_core_stress_pdf.py [output.pdf]

The default path is scratch/core_stress_massive.pdf, which stays out of git.
"""

from __future__ import annotations

import sys
from pathlib import Path

PAGE_COUNT = 100
TABLE_PAGE = 42

PAGE_ONE = (
    "Morning Reading Room Brief",
    [
        "The north desk opened with forty large-print novels labeled for the morning queue.",
        "A volunteer checked the audio-guide batteries before the first patron arrived at nine.",
        "Staff kept the quiet study tables clear of yesterday's returned magazines.",
    ],
)

PAGE_LAST = (
    "Year-End Shelf Closeout",
    [
        "The archive team sealed the December acquisition log after the last donor box was counted.",
        "Winter interns moved the remaining braille catalogs into the climate-controlled cage.",
        "No unread January hold stayed on the public shelf when the building locked for the year.",
    ],
)

PLACES = [
    "the north hall",
    "the south stacks",
    "the quiet room",
    "audio booth three",
    "the braille cage",
    "the donor alcove",
    "the children corner",
    "the map cabinet",
    "the periodical wall",
    "the reserve desk",
    "the music loft",
    "the atlas aisle",
]

ITEMS = [
    "large-print novels",
    "audio guides",
    "braille volumes",
    "map folios",
    "periodical bins",
    "reserve slips",
    "picture books",
    "donor boxes",
    "music scores",
    "atlas cases",
    "newspaper rods",
    "captioned films",
]

PEOPLE = [
    "Amina",
    "Luis",
    "Priya",
    "Owen",
    "Helena",
    "Mateo",
    "Nora",
    "Samir",
    "June",
    "Felix",
    "Rosa",
    "Ivan",
]

TOOLS = [
    "barcode wand",
    "label printer",
    "shelf light",
    "cart brake",
    "battery tester",
    "date stamp",
]

JOBS = [
    "intake",
    "shelving",
    "hold",
    "repair",
    "label",
    "inventory",
    "delivery",
]

SHIFTS = ["Morning", "Afternoon", "Evening", "Night"]

TABLE_ROWS = [
    ("Format", "Condition", "Location"),
    ("Large print", "Ready for pickup", "North hall"),
    ("Audio guides", "Batteries replaced", "Booth three"),
    ("Braille volumes", "Awaiting labels", "Climate cage"),
    ("Map folios", "In review", "Cabinet east"),
]


def pdf_escape(text: str) -> str:
    return text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def slip_page(page_num: int) -> tuple[str, list[str], list[tuple[str, str, str]] | None]:
    slip = f"{page_num:03d}"
    place = PLACES[page_num % len(PLACES)]
    item = ITEMS[(page_num * 3) % len(ITEMS)]
    person = PEOPLE[(page_num * 5) % len(PEOPLE)]
    tool = TOOLS[page_num % len(TOOLS)]
    other = PLACES[(page_num * 2 + 3) % len(PLACES)]
    other_item = ITEMS[(page_num * 4 + 1) % len(ITEMS)]
    count = 11 + (page_num * 5) % 80
    hour = 8 + (page_num % 10)
    minute = (page_num * 7) % 60
    clock = f"{hour}:{minute:02d}"
    heading = f"{SHIFTS[page_num % len(SHIFTS)]} {JOBS[page_num % len(JOBS)]} notes, slip {slip}"
    kind = page_num % 3
    if kind == 0:
        sentences = [
            f"Slip {slip} records that {person} moved {count} {item} into {place} at {clock}.",
            f"The {tool} on slip {slip} cleared {count} spine labels before the cart left {place}.",
            f"Slip {slip} asks the next shift to hold {count} spaces at {other} for {other_item}.",
        ]
    elif kind == 1:
        sentences = [
            f"At {clock}, slip {slip} shows {person} finished labeling {count} {item} in {place}.",
            f"A {tool} fault on slip {slip} delayed {count} {other_item} that were due at {other}.",
            f"Slip {slip} closes with {count} {item} staged for the {clock} pickup at {place}.",
        ]
    else:
        sentences = [
            f"{person} signed slip {slip} after counting {count} {item} on the shelves in {place}.",
            f"Slip {slip} notes the {tool} confirmed {count} {other_item} were ready at {other} by {clock}.",
            f"The follow-up on slip {slip} keeps {count} {item} off the public cart until {clock}.",
        ]
    table = TABLE_ROWS if page_num == TABLE_PAGE else None
    return heading, sentences, table


def page_content(page_num: int) -> tuple[str, list[str], list[tuple[str, str, str]] | None]:
    if page_num == 1:
        return PAGE_ONE[0], list(PAGE_ONE[1]), None
    if page_num == PAGE_COUNT:
        return PAGE_LAST[0], list(PAGE_LAST[1]), None
    return slip_page(page_num)


def content_stream(page_num: int) -> bytes:
    heading, sentences, table = page_content(page_num)
    parts = ["BT", "/F1 20 Tf", f"1 0 0 1 72 730 Tm ({pdf_escape(heading)}) Tj", "/F2 12 Tf"]
    y = 690
    for sentence in sentences:
        parts.append(f"1 0 0 1 72 {y} Tm ({pdf_escape(sentence)}) Tj")
        y -= 28
    if table:
        y = 560
        columns = (72, 250, 430)
        for row_index, row in enumerate(table):
            parts.append("/F1 11 Tf" if row_index == 0 else "/F2 11 Tf")
            for x, cell in zip(columns, row):
                parts.append(f"1 0 0 1 {x} {y} Tm ({pdf_escape(cell)}) Tj")
            y -= 24
    parts.append("ET")
    return ("\n".join(parts) + "\n").encode("ascii")


def build_pdf(page_count: int = PAGE_COUNT) -> bytes:
    streams = [content_stream(i) for i in range(1, page_count + 1)]
    objects: list[bytes | None] = [None, None, None, None]
    objects[2] = b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>"
    objects[3] = b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
    for index, stream in enumerate(streams):
        content_id = 6 + index * 2
        objects.append(
            (
                f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                f"/Contents {content_id} 0 R /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> >>"
            ).encode("ascii")
        )
        objects.append(
            f"<< /Length {len(stream)} >>\nstream\n".encode("ascii") + stream + b"endstream"
        )
    kids = " ".join(f"{5 + i * 2} 0 R" for i in range(page_count))
    objects[1] = f"<< /Type /Pages /Kids [{kids}] /Count {page_count} >>".encode("ascii")
    objects[0] = b"<< /Type /Catalog /Pages 2 0 R >>"

    out = bytearray(b"%PDF-1.4\n")
    offsets = []
    for number, obj in enumerate(objects, start=1):
        offsets.append(len(out))
        out += f"{number} 0 obj\n".encode("ascii") + obj + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n".encode("ascii")
    out += b"0000000000 65535 f \n"
    for offset in offsets:
        out += f"{offset:010d} 00000 n \n".encode("ascii")
    out += (
        f"trailer << /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
    ).encode("ascii")
    return bytes(out)


def assert_distinct(page_count: int = PAGE_COUNT) -> None:
    headings = []
    sentences = []
    table_pages = 0
    for page_num in range(1, page_count + 1):
        heading, body, table = page_content(page_num)
        if not heading or len(body) < 2:
            raise SystemExit(f"page {page_num} is missing a heading or sentences")
        headings.append(heading)
        sentences.extend(body)
        if table is not None:
            if len(table) < 3 or any(len(row) < 2 for row in table):
                raise SystemExit(f"page {page_num} table is not multi-row")
            table_pages += 1
    if table_pages < 1:
        raise SystemExit("no table page")
    if len(set(headings)) != page_count:
        raise SystemExit("headings are not unique")
    if len(set(sentences)) != len(sentences):
        raise SystemExit("a sentence is repeated")
    first = " ".join(page_content(1)[1])
    last = " ".join(page_content(page_count)[1])
    if first == last or not first or not last:
        raise SystemExit("page 1 and the last page share a paragraph")
    shared = set(page_content(1)[1]) & set(page_content(page_count)[1])
    if shared:
        raise SystemExit(f"page 1 and the last page share sentences: {shared}")
    if any("Ordinary text on this page" in sentence for sentence in sentences):
        raise SystemExit("generic stress sentence is still present")


def main() -> None:
    assert_distinct()
    if len(sys.argv) > 1:
        output = Path(sys.argv[1])
    else:
        output = Path(__file__).resolve().parents[1] / "scratch" / "core_stress_massive.pdf"
    output.parent.mkdir(parents=True, exist_ok=True)
    payload = build_pdf()
    output.write_bytes(payload)
    print(f"{output}\t{len(payload)}\tpages={PAGE_COUNT}\ttable_page={TABLE_PAGE}")


if __name__ == "__main__":
    main()
