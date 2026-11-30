#!/usr/bin/env python3
"""
Generate an exact-scale A4 vector PDF chessboard for OpenCV camera intrinsics calibration.

Default specification:
- Paper: A4 Landscape (297.0 mm x 210.0 mm)
- Pattern: 10 x 7 squares => 9 x 6 inner corners (asymmetric to avoid 180-deg ambiguity)
- Square size: 25.0 mm x 25.0 mm (total board: 250.0 mm x 175.0 mm)
- Includes a 100.0 mm verification scale bar at the bottom to confirm 100% print scale.
"""

from __future__ import annotations

import argparse
from pathlib import Path

PT_PER_MM = 72.0 / 25.4


def mm(val: float) -> float:
    return val * PT_PER_MM


def build_a4_chessboard_pdf(
    inner_cols: int = 9,
    inner_rows: int = 6,
    square_mm: float = 25.0,
) -> bytes:
    squares_x = inner_cols + 1
    squares_y = inner_rows + 1

    # A4 landscape dimensions in mm
    page_w_mm = 297.0
    page_h_mm = 210.0

    board_w_mm = squares_x * square_mm
    board_h_mm = squares_y * square_mm

    if board_w_mm > page_w_mm - 16.0 or board_h_mm > page_h_mm - 20.0:
        raise ValueError(
            f"Board {board_w_mm:.1f}x{board_h_mm:.1f} mm exceeds safe A4 printable margins "
            f"(max {page_w_mm - 16.0:.1f}x{page_h_mm - 20.0:.1f} mm)."
        )

    origin_x_mm = (page_w_mm - board_w_mm) / 2.0
    origin_y_mm = (page_h_mm - board_h_mm) / 2.0 + 1.5  # slightly above bottom scale bar

    commands: list[str] = []

    # 1. Pure white background
    commands.append("1 1 1 rg")
    commands.append(f"0 0 {mm(page_w_mm):.4f} {mm(page_h_mm):.4f} re f")

    # 2. Chessboard black squares
    commands.append("0 0 0 rg")
    for row in range(squares_y):
        for col in range(squares_x):
            if (row + col) % 2 == 0:
                x = mm(origin_x_mm + col * square_mm)
                # Row 0 at top of board
                y = mm(origin_y_mm + (squares_y - 1 - row) * square_mm)
                s = mm(square_mm)
                commands.append(f"{x:.4f} {y:.4f} {s:.4f} {s:.4f} re f")

    # 3. Subtle light-gray outer border around the white quiet zone? No—keep quiet zone pure white!
    # Header metadata (ASCII for built-in PDF Helvetica font compatibility)
    commands.append("0.25 0.25 0.25 rg")
    header_text = (
        f"AspFlux Camera Calibration Chessboard  |  "
        f"Inner Corners: {inner_cols} x {inner_rows} ({squares_x} x {squares_y} squares)  |  "
        f"Square Size: {square_mm:.1f} mm  |  A4 Landscape (297 x 210 mm)"
    )
    commands.append("BT")
    commands.append("/F1 9 Tf")
    commands.append(f"{mm(12.0):.4f} {mm(page_h_mm - 8.0):.4f} Td")
    commands.append(f"({header_text}) Tj")
    commands.append("ET")

    # 4. Bottom 100.0 mm verification ruler + print instruction
    bar_x0 = 12.0
    bar_y = 6.5
    bar_len = 100.0
    commands.append("0 0 0 RG")
    commands.append("0.75 w")
    # Main horizontal 100mm line
    commands.append(f"{mm(bar_x0):.4f} {mm(bar_y):.4f} m {mm(bar_x0 + bar_len):.4f} {mm(bar_y):.4f} l S")
    # Ticks at 0, 50, 100 mm
    for offset, tick_h in ((0.0, 2.5), (50.0, 1.5), (100.0, 2.5)):
        tx = mm(bar_x0 + offset)
        commands.append(f"{tx:.4f} {mm(bar_y - tick_h):.4f} m {tx:.4f} {mm(bar_y + tick_h):.4f} l S")

    footer_text = (
        "100.0 mm Scale Check  |  IMPORTANT: Print at 100% / Actual Size (Disable Fit-to-Page) "
        "and mount flat on a rigid board."
    )
    commands.append("BT")
    commands.append("/F1 8.5 Tf")
    commands.append(f"{mm(bar_x0 + bar_len + 4.0):.4f} {mm(bar_y - 1.2):.4f} Td")
    commands.append(f"({footer_text}) Tj")
    commands.append("ET")

    stream_bytes = ("\n".join(commands) + "\n").encode("ascii")

    # Assemble minimal valid PDF 1.4 with xref table
    objects: list[bytes] = [
        b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
        b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
        (
            f"3 0 obj\n<< /Type /Page /Parent 2 0 R "
            f"/MediaBox [0 0 {mm(page_w_mm):.4f} {mm(page_h_mm):.4f}] "
            f"/Resources << /Font << /F1 4 0 R >> >> "
            f"/Contents 5 0 R >>\nendobj\n"
        ).encode("ascii"),
        b"4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n",
        (
            f"5 0 obj\n<< /Length {len(stream_bytes)} >>\nstream\n".encode("ascii")
            + stream_bytes
            + b"endstream\nendobj\n"
        ),
    ]

    pdf = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets: list[int] = [0]
    for obj in objects:
        offsets.append(len(pdf))
        pdf.extend(obj)

    xref_pos = len(pdf)
    pdf.extend(f"xref\n0 {len(objects) + 1}\n".encode("ascii"))
    pdf.extend(b"0000000000 65535 f \n")
    for off in offsets[1:]:
        pdf.extend(f"{off:010d} 00000 n \n".encode("ascii"))

    pdf.extend(
        (
            f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\n"
            f"startxref\n{xref_pos}\n%%EOF\n"
        ).encode("ascii")
    )
    return bytes(pdf)


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate A4 chessboard calibration PDF.")
    parser.add_argument("--inner-cols", type=int, default=9, help="Inner corners horizontally (default: 9)")
    parser.add_argument("--inner-rows", type=int, default=6, help="Inner corners vertically (default: 6)")
    parser.add_argument("--square-mm", type=float, default=25.0, help="Square side length in mm (default: 25.0)")
    parser.add_argument(
        "--output",
        type=Path,
        default=Path("calibration/chessboard_9x6_25mm_A4.pdf"),
        help="Output PDF path",
    )
    args = parser.parse_args()

    pdf_bytes = build_a4_chessboard_pdf(
        inner_cols=args.inner_cols,
        inner_rows=args.inner_rows,
        square_mm=args.square_mm,
    )
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(pdf_bytes)
    print(f"Generated {args.output.resolve()} ({len(pdf_bytes)} bytes)")


if __name__ == "__main__":
    main()
