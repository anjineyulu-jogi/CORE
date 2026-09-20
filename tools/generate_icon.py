"""
Generates Play Store launch assets:
1. 512x512 App Icon PNG
2. 1024x500 Feature Graphic PNG
"""
import math
import os
try:
    from PIL import Image, ImageDraw, ImageFont
except ImportError:
    import sys
    sys.exit(0)

def draw_logo(draw, offset_x, offset_y, scale):
    def s(v): return v * scale

    # Facet 1: Far Left - Lime (#00E676)
    f1 = [(offset_x + s(39), offset_y + s(37)), (offset_x + s(44), offset_y + s(27)), (offset_x + s(49), offset_y + s(35))]
    draw.polygon(f1, fill=(0, 230, 118, 255))

    # Facet 2: Mid Left - Cyan (#00E5FF)
    f2 = [(offset_x + s(48), offset_y + s(32)), (offset_x + s(54), offset_y + s(20)), (offset_x + s(58), offset_y + s(32))]
    draw.polygon(f2, fill=(0, 229, 255, 255))

    # Facet 3: Center Peak - Amber Gold (#FFD600)
    f3 = [(offset_x + s(56), offset_y + s(28)), (offset_x + s(62), offset_y + s(16)), (offset_x + s(68), offset_y + s(28))]
    draw.polygon(f3, fill=(255, 214, 0, 255))

    # Facet 4: Mid Right - Azure Cobalt (#2979FF)
    f4 = [(offset_x + s(66), offset_y + s(32)), (offset_x + s(74), offset_y + s(22)), (offset_x + s(76), offset_y + s(34))]
    draw.polygon(f4, fill=(41, 121, 255, 255))

    # Facet 5: Far Right - Electric Purple (#7C4DFF)
    f5 = [(offset_x + s(73), offset_y + s(38)), (offset_x + s(83), offset_y + s(30)), (offset_x + s(80), offset_y + s(42))]
    draw.polygon(f5, fill=(124, 77, 255, 255))

    # Center (53, 58)
    cx = offset_x + s(53)
    cy = offset_y + s(58)

    # Outer Geometric 'C'
    r_outer = s(21.5)
    w_outer = max(2, int(s(6)))
    bbox_outer = [cx - r_outer, cy - r_outer, cx + r_outer, cy + r_outer]
    draw.arc(bbox_outer, start=40, end=320, fill=(0, 229, 255, 255), width=w_outer)

    # Inner Geometric 'C'
    r_inner = s(14)
    w_inner = max(1, int(s(3.5)))
    bbox_inner = [cx - r_inner, cy - r_inner, cx + r_inner, cy + r_inner]
    draw.arc(bbox_inner, start=45, end=315, fill=(0, 230, 118, 255), width=w_inner)

    # Center Dot
    r_dot = s(2.5)
    bbox_dot = [cx - r_dot, cy - r_dot, cx + r_dot, cy + r_dot]
    draw.ellipse(bbox_dot, fill=(255, 214, 0, 255))

def generate_play_store_icon(output_path: str):
    size = 512
    img = Image.new("RGBA", (size, size), (11, 19, 43, 255))
    draw = ImageDraw.Draw(img)
    draw.polygon([(0, 0), (size, size), (size, 0)], fill=(28, 37, 65, 115))

    scale = size / 108.0
    draw_logo(draw, 0, 0, scale)

    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    img.save(output_path, "PNG")
    print(f"Generated Play Store icon at {output_path}")

def generate_feature_graphic(output_path: str):
    width, height = 1024, 500
    img = Image.new("RGBA", (width, height), (11, 19, 43, 255))
    draw = ImageDraw.Draw(img)

    # Gradient-like diagonal facet background
    draw.polygon([(0, 0), (width, height), (width, 0)], fill=(28, 37, 65, 120))
    draw.polygon([(0, int(height * 0.4)), (int(width * 0.6), height), (0, height)], fill=(16, 25, 48, 160))

    # Draw branded logo on left side
    logo_size = 320
    scale = logo_size / 108.0
    draw_logo(draw, 100, 90, scale)

    # Text rendering
    try:
        font_title = ImageFont.truetype("arialbd.ttf", 68)
        font_sub = ImageFont.truetype("arial.ttf", 28)
        font_tag = ImageFont.truetype("arialbd.ttf", 22)
    except Exception:
        font_title = ImageFont.load_default()
        font_sub = ImageFont.load_default()
        font_tag = ImageFont.load_default()

    # Title
    draw.text((470, 150), "CORE", fill=(255, 255, 255, 255), font=font_title)
    # Tag badge
    draw.rounded_rectangle([470, 235, 870, 275], radius=8, fill=(0, 229, 255, 40), outline=(0, 229, 255, 180), width=2)
    draw.text((485, 244), "ACCESSIBLE DOCUMENT READER", fill=(0, 229, 255, 255), font=font_tag)
    # Subtitle
    draw.text((470, 300), "Strict 1:1 TalkBack Semantics", fill=(255, 214, 0, 255), font=font_sub)
    draw.text((470, 340), "Complex DOCX Tables • Zero Duplicates", fill=(200, 210, 230, 255), font=font_sub)

    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    img.save(output_path, "PNG")
    print(f"Generated Feature Graphic at {output_path}")

if __name__ == "__main__":
    base_dir = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "store_assets")
    generate_play_store_icon(os.path.join(base_dir, "play_store_512.png"))
    generate_feature_graphic(os.path.join(base_dir, "feature_graphic_1024x500.png"))
