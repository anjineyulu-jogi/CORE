"""
Generates a 512x512 high-resolution Play Store icon PNG matching the CORE vector brand.
"""
import math
import os
try:
    from PIL import Image, ImageDraw
except ImportError:
    import sys
    sys.exit(0)

def generate_play_store_icon(output_path: str):
    size = 512
    img = Image.new("RGBA", (size, size), (11, 19, 43, 255)) # Deep navy background
    draw = ImageDraw.Draw(img)

    # Subtle diagonal background polygon
    draw.polygon([(0, 0), (size, size), (size, 0)], fill=(28, 37, 65, 115))

    # Scale factor from 108dp viewport to 512px
    scale = size / 108.0

    def s(x): return x * scale

    # Facet 1: Far Left - Lime (#00E676)
    f1 = [(s(39), s(37)), (s(44), s(27)), (s(49), s(35))]
    draw.polygon(f1, fill=(0, 230, 118, 255))

    # Facet 2: Mid Left - Cyan (#00E5FF)
    f2 = [(s(48), s(32)), (s(54), s(20)), (s(58), s(32))]
    draw.polygon(f2, fill=(0, 229, 255, 255))

    # Facet 3: Center Peak - Amber Gold (#FFD600)
    f3 = [(s(56), s(28)), (s(62), s(16)), (s(68), s(28))]
    draw.polygon(f3, fill=(255, 214, 0, 255))

    # Facet 4: Mid Right - Azure Cobalt (#2979FF)
    f4 = [(s(66), s(32)), (s(74), s(22)), (s(76), s(34))]
    draw.polygon(f4, fill=(41, 121, 255, 255))

    # Facet 5: Far Right - Electric Purple (#7C4DFF)
    f5 = [(s(73), s(38)), (s(83), s(30)), (s(80), s(42))]
    draw.polygon(f5, fill=(124, 77, 255, 255))

    # Outer Geometric 'C'
    # Center (s(53), s(58)), outer radius s(22), inner radius s(16)
    cx, cy = s(53), s(58)
    r_outer = s(21.5)
    w_outer = int(s(6))
    bbox_outer = [cx - r_outer, cy - r_outer, cx + r_outer, cy + r_outer]
    draw.arc(bbox_outer, start=40, end=320, fill=(0, 229, 255, 255), width=w_outer)

    # Inner Geometric 'C'
    r_inner = s(14)
    w_inner = int(s(3.5))
    bbox_inner = [cx - r_inner, cy - r_inner, cx + r_inner, cy + r_inner]
    draw.arc(bbox_inner, start=45, end=315, fill=(0, 230, 118, 255), width=w_inner)

    # Center Sparkle Dot
    r_dot = s(2.5)
    bbox_dot = [cx - r_dot, cy - r_dot, cx + r_dot, cy + r_dot]
    draw.ellipse(bbox_dot, fill=(255, 214, 0, 255))

    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    img.save(output_path, "PNG")
    print(f"Generated Play Store icon at {output_path}")

if __name__ == "__main__":
    out = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "store_assets", "play_store_512.png")
    generate_play_store_icon(out)
