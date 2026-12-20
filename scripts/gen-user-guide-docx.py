#!/usr/bin/env python3
"""Render docs/USER-GUIDE.md -> docs/BlanketRun-User-Guide.docx.

The Markdown file is the single source of truth; this script renders the subset of Markdown the guide
uses (headings, paragraphs, **bold**/*italic*/`code`, bullet + numbered lists, tables, > blockquotes,
fenced ``` code blocks, ![images](...) and --- rules) into a styled Word document. Re-run after editing
the guide:  python scripts/gen-user-guide-docx.py   (needs python-docx: pip install python-docx)
"""
import os
import re
from docx import Document
from docx.shared import Pt, RGBColor, Inches
from docx.enum.text import WD_ALIGN_PARAGRAPH

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "docs", "USER-GUIDE.md")
OUT = os.path.join(ROOT, "docs", "BlanketRun-User-Guide.docx")
DOCS = os.path.join(ROOT, "docs")

ACCENT = RGBColor(0x1D, 0x4E, 0xD8)
DARK = RGBColor(0x11, 0x18, 0x27)
MUTED = RGBColor(0x55, 0x5A, 0x66)
CODE = RGBColor(0x9A, 0x34, 0x12)

doc = Document()
normal = doc.styles["Normal"]
normal.font.name = "Calibri"
normal.font.size = Pt(11)
for name, rgb, size in [("Title", ACCENT, 28), ("Heading 1", ACCENT, 16), ("Heading 2", DARK, 13),
                        ("Heading 3", DARK, 11.5)]:
    st = doc.styles[name]
    st.font.color.rgb = rgb
    st.font.name = "Calibri"
    st.font.size = Pt(size)
    st.font.bold = True

INLINE = re.compile(r"(\*\*.+?\*\*|`[^`]+`|\*[^*]+?\*)")

def add_inline(p, text):
    """Add text to paragraph p, honoring **bold**, *italic*, `code`."""
    for seg in INLINE.split(text):
        if not seg:
            continue
        if seg.startswith("**") and seg.endswith("**"):
            r = p.add_run(seg[2:-2]); r.font.bold = True
        elif seg.startswith("`") and seg.endswith("`"):
            r = p.add_run(seg[1:-1]); r.font.name = "Consolas"; r.font.color.rgb = CODE
        elif seg.startswith("*") and seg.endswith("*"):
            r = p.add_run(seg[1:-1]); r.font.italic = True
        else:
            p.add_run(seg)

def para(text="", style=None, space_after=6):
    p = doc.add_paragraph(style=style) if style else doc.add_paragraph()
    if text:
        add_inline(p, text)
    p.paragraph_format.space_after = Pt(space_after)
    return p

def blockquote(lines):
    p = doc.add_paragraph()
    p.paragraph_format.left_indent = Inches(0.3)
    p.paragraph_format.space_after = Pt(8)
    add_inline(p, " ".join(lines))
    for r in p.runs:
        r.font.italic = True
        if r.font.color.rgb is None:
            r.font.color.rgb = MUTED

def code_block(lines):
    p = doc.add_paragraph()
    p.paragraph_format.left_indent = Inches(0.3)
    p.paragraph_format.space_after = Pt(8)
    r = p.add_run("\n".join(lines))
    r.font.name = "Consolas"; r.font.size = Pt(10); r.font.color.rgb = DARK

def table(rows):
    header, body = rows[0], rows[2:]  # rows[1] is the |---| separator
    t = doc.add_table(rows=1, cols=len(header))
    t.style = "Light Grid Accent 1"
    for i, cell in enumerate(header):
        c = t.rows[0].cells[i].paragraphs[0]
        add_inline(c, cell)
        for run in c.runs:
            run.font.bold = True
    for row in body:
        cells = t.add_row().cells
        for i, cell in enumerate(row[:len(header)]):
            add_inline(cells[i].paragraphs[0], cell)
    doc.add_paragraph().paragraph_format.space_after = Pt(6)

def split_row(line):
    return [c.strip() for c in line.strip().strip("|").split("|")]

IMG = re.compile(r"^!\[.*?\]\((.+?)\)\s*$")

with open(SRC, encoding="utf-8") as f:
    lines = f.read().splitlines()

i = 0
while i < len(lines):
    line = lines[i]
    stripped = line.strip()

    if stripped.startswith("```"):                         # fenced code
        buf = []
        i += 1
        while i < len(lines) and not lines[i].strip().startswith("```"):
            buf.append(lines[i]); i += 1
        code_block(buf); i += 1; continue

    if not stripped:                                       # blank
        i += 1; continue

    if stripped == "---":                                  # horizontal rule
        i += 1; continue

    m = IMG.match(stripped)
    if m:                                                  # image
        path = os.path.join(DOCS, m.group(1))
        if os.path.exists(path):
            doc.add_picture(path, width=Inches(6.0))
            doc.paragraphs[-1].alignment = WD_ALIGN_PARAGRAPH.CENTER
        i += 1; continue

    if stripped.startswith("|"):                           # table block
        rows = []
        while i < len(lines) and lines[i].strip().startswith("|"):
            rows.append(split_row(lines[i])); i += 1
        table(rows); continue

    if stripped.startswith(">"):                           # blockquote block
        buf = []
        while i < len(lines) and lines[i].strip().startswith(">"):
            buf.append(lines[i].strip()[1:].strip()); i += 1
        blockquote(buf); continue

    if stripped.startswith("### "):
        para(stripped[4:], style="Heading 3"); i += 1; continue
    if stripped.startswith("## "):
        para(stripped[3:], style="Heading 1"); i += 1; continue
    if stripped.startswith("# "):
        para(stripped[2:], style="Title"); i += 1; continue

    if re.match(r"^\d+\.\s", stripped):                    # numbered item (join continuations)
        text = re.sub(r"^\d+\.\s", "", stripped)
        i += 1
        while i < len(lines) and lines[i].strip() and not re.match(
                r"^(\d+\.\s|[-*]\s|#|>|\||```|!\[)", lines[i].strip()) and lines[i].startswith(" "):
            text += " " + lines[i].strip(); i += 1
        add_inline(doc.add_paragraph(style="List Number"), text); continue

    if stripped.startswith("- ") or stripped.startswith("* "):   # bullet (join continuations)
        text = stripped[2:]
        i += 1
        while i < len(lines) and lines[i].strip() and not re.match(
                r"^(\d+\.\s|[-*]\s|#|>|\||```|!\[)", lines[i].strip()) and lines[i].startswith(" "):
            text += " " + lines[i].strip(); i += 1
        add_inline(doc.add_paragraph(style="List Bullet"), text); continue

    # paragraph (join wrapped lines until a blank or a block starter)
    buf = [stripped]
    i += 1
    while i < len(lines) and lines[i].strip() and not re.match(
            r"^(\d+\.\s|[-*]\s|#|>|\||```|!\[|---)", lines[i].strip()):
        buf.append(lines[i].strip()); i += 1
    para(" ".join(buf))

doc.save(OUT)
print("WROTE", OUT)
print("size", os.path.getsize(OUT), "bytes")
