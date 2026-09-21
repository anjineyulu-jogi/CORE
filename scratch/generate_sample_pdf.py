import os

def create_pdf():
    # PDF stream content
    # Note: PDF coordinates origin (0,0) is at BOTTOM-LEFT.
    # Letter is 612 x 792.
    # Y = 740 is near top.
    content_stream = """
BT
/F2 18 Tf
54 740 Td
(Universal Screen Reader Accessibility for Digital Documents) Tj
ET

BT
/F1 11 Tf
54 715 Td
(Authors: Dr. A. Johnson, E. Vance | Core Research Accessibility Lab) Tj
ET

BT
/F1 10 Tf
54 695 Td
(Abstract: Digital document accessibility requires strict semantic integrity, robust column) Tj
0 -14 Td
(segmentation, and cell-by-cell navigation for screen reader users.) Tj
ET

% LEFT COLUMN: X = 54, Y = 640 down to 480
BT
/F2 13 Tf
54 650 Td
(1. Introduction & Methodology) Tj
ET

BT
/F1 10 Tf
54 630 Td
(Traditional screen readers struggle with two-column) Tj
0 -14 Td
(layouts because text rendering commands alternate) Tj
0 -14 Td
(between columns. By utilizing XY-Cut whitespace) Tj
0 -14 Td
(projection, the parser isolates the left column and) Tj
0 -14 Td
(reads it completely from top to bottom before) Tj
0 -14 Td
(advancing to the right column.) Tj
0 -20 Td
(This prevents disorienting horizontal interleaving) Tj
0 -14 Td
(and preserves narrative coherence for TalkBack users.) Tj
ET

% RIGHT COLUMN: X = 320, Y = 650 down to 480
BT
/F2 13 Tf
320 650 Td
(2. Accessibility Benchmarks) Tj
ET

BT
/F1 10 Tf
320 630 Td
(Our evaluation demonstrates that spatial clustering) Tj
0 -14 Td
(eliminates merged column artifacts across 100% of) Tj
0 -14 Td
(standard academic test papers. The reader maps) Tj
0 -14 Td
(every visual element to semantic DocumentNode) Tj
0 -14 Td
(structures, maintaining strict 1:1 parity.) Tj
0 -20 Td
(Users navigating via the TalkBack rotor experience) Tj
0 -14 Td
(flawless heading jumping and paragraph flow.) Tj
ET

% ACCOUNTING & FINANCIAL TABLE: Spanning width, Y = 430 down to 330
BT
/F2 12 Tf
54 440 Td
(Financial Statement: Accessibility Research Budget (USD)) Tj
ET

% Table Header: Y = 415
BT
/F2 10 Tf
54 415 Td
(Research Domain) Tj
160 0 Td
(Allocated) Tj
120 0 Td
(Expended) Tj
120 0 Td
(Variance) Tj
ET

% Table Row 1: Y = 395
BT
/F1 10 Tf
54 395 Td
(Parser Engine Dev) Tj
160 0 Td
($45,000) Tj
120 0 Td
($41,200) Tj
120 0 Td
(+$3,800) Tj
ET

% Table Row 2: Y = 375
BT
/F1 10 Tf
54 375 Td
(Screen Reader QA) Tj
160 0 Td
($32,000) Tj
120 0 Td
($30,500) Tj
120 0 Td
(+$1,500) Tj
ET

% Table Row 3: Y = 355
BT
/F1 10 Tf
54 355 Td
(User Testing Studies) Tj
160 0 Td
($28,000) Tj
120 0 Td
($26,000) Tj
120 0 Td
(+$2,000) Tj
ET

% Table Row 4: Y = 335
BT
/F1 10 Tf
54 335 Td
(Infrastructure Setup) Tj
160 0 Td
($15,000) Tj
120 0 Td
($14,800) Tj
120 0 Td
(+$200) Tj
ET

% BULLET LIST: Y = 290
BT
/F2 12 Tf
54 290 Td
(Key Engineering Highlights) Tj
ET

BT
/F1 10 Tf
54 268 Td
(\\(bullet\\) 100% offline parsing with zero data leakage or network calls) Tj
0 -16 Td
(\\(bullet\\) Interactive cell-by-cell table navigation for blind users) Tj
0 -16 Td
(\\(bullet\\) Zero horizontal text interleaving in multi-column research papers) Tj
ET
"""
    # Replace \(bullet\) with bullet symbol
    content_stream = content_stream.replace("\\(bullet\\)", "\\225")

    content_bytes = content_stream.strip().encode("latin1")
    length = len(content_bytes)

    objects = []
    # 1: Catalog
    objects.append("<< /Type /Catalog /Pages 2 0 R >>")
    # 2: Pages
    objects.append("<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
    # 3: Page
    objects.append(
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        "/Resources << /Font << /F1 4 0 R /F2 5 0 R >> >> "
        "/Contents 6 0 R >>"
    )
    # 4: Font F1 (Helvetica)
    objects.append("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    # 5: Font F2 (Helvetica-Bold)
    objects.append("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>")
    # 6: Stream
    stream_obj = f"<< /Length {length} >>\nstream\n".encode("latin1") + content_bytes + b"\nendstream"

    # Assemble PDF
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = []

    for i in range(5):
        offsets.append(len(out))
        out.extend(f"{i+1} 0 obj\n{objects[i]}\nendobj\n".encode("latin1"))

    offsets.append(len(out))
    out.extend(b"6 0 obj\n" + stream_obj + b"\nendobj\n")

    xref_offset = len(out)
    out.extend(f"xref\n0 7\n0000000000 65535 f \n".encode("latin1"))
    for offset in offsets:
        out.extend(f"{offset:010d} 00000 n \n".encode("latin1"))

    out.extend(f"trailer\n<< /Size 7 /Root 1 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n".encode("latin1"))

    target_path = r"C:\Users\jogia\Desktop\CORE\app\src\main\assets\sample_document.pdf"
    os.makedirs(os.path.dirname(target_path), exist_ok=True)
    with open(target_path, "wb") as f:
        f.write(out)
    print(f"Generated valid PDF at {target_path} ({len(out)} bytes)")

if __name__ == "__main__":
    create_pdf()
