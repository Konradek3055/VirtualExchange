"""Generuje atlas czcionki silnika (DejaVu Sans Bold, licencja Bitstream Vera) → src/render/font_atlas.h

    python3 engine/tools/gen_font.py
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
SIZE = 26
# ASCII, Latin-1 (niemiecki, hiszpański, francuski, portugalski…), Latin Extended-A (polski, czeski, węgierski…)
CHARS = "".join(chr(c) for c in range(32, 127)) + "".join(chr(c) for c in range(0xA1, 0x180) if c != 0xAD)
CHARS += "°•→←↑↓★♥♪✓■…–—„”“‘’·×÷€"
CHARS = "".join(dict.fromkeys(CHARS))
W, H = 512, 512
font = ImageFont.truetype(FONT, SIZE)
img = Image.new("L", (W, H), 0)
d = ImageDraw.Draw(img)
asc, desc = font.getmetrics()
x, y, rowh = 1, 1, asc + desc + 2
glyphs = []
for ch in CHARS:
    l, t, r, b = font.getbbox(ch)
    w = max(1, r - l)
    adv = font.getlength(ch)
    if x + w + 2 >= W:
        x = 1
        y += rowh
    d.text((x - l, y), ch, font=font, fill=255)
    # prostokąt glifu w atlasie: całą wysokość linii (asc+desc), przesunięcie l
    glyphs.append((ord(ch), x, y, w, asc + desc, l, adv))
    x += w + 2
assert y + rowh < H, "atlas za mały"
data = img.tobytes()
out = ["// Wygenerowane przez tools/gen_font.py – nie edytować ręcznie.", "#pragma once", "#include <cstdint>",
       "namespace vxe { namespace font {",
       f"constexpr int ATLAS_W = {W}, ATLAS_H = {H}, LINE_H = {asc + desc}, ASCENT = {asc};",
       "struct Glyph { uint32_t cp; uint16_t x, y, w, h; int16_t xoff; float adv; };",
       f"constexpr int GLYPHS = {len(glyphs)};",
       "static const Glyph glyphs[GLYPHS] = {"]
out += [f"  {{{cp}, {gx}, {gy}, {gw}, {gh}, {xo}, {adv:.2f}f}}," for cp, gx, gy, gw, gh, xo, adv in glyphs]
out += ["};", "static const uint8_t atlas[] = {"]
row = []
for i, v in enumerate(data):
    row.append(str(v))
    if len(row) == 64:
        out.append(",".join(row) + ",")
        row = []
if row:
    out.append(",".join(row) + ",")
out += ["};", "}}  // namespace vxe::font", ""]
(ROOT / "src/render/font_atlas.h").write_text("\n".join(out))
img.save("/tmp/font_atlas.png")
print("glify:", len(glyphs), "rozmiar:", len(data))
