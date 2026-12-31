#!/usr/bin/env python3
"""Makes the website's icons, social images and the shots taken from art/screenshots.

    python3 tools/web-images.py --font Nunito.ttf      (needs Pillow; the results are in git)

The font is only for the text of the social images: any variable TrueType font with a Bold
weight, or a bold one. Without --font the social images are left as they are.
"""
import argparse
import os

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WEB = os.path.join(ROOT, "web")
ICONS = os.path.join(WEB, "icons")
BG, CARD, LINE, TEXT, MUTED, ACCENT = "#0b0d11", "#161b24", "#2a3240", "#e8ecf2", "#9aa4b2", "#34d399"

# art/screenshots/<source> -> web/screenshots/<name>.webp and web/screenshots/hd/<name>.webp
SHOTS = {
    "07_plugins": "60_plugins",
    "08_opencode": "61_opencode",
    "10_mcp": "62_mcp",
    "09_app_memory": "63_app_memory",
    "11_connections": "64_connections",
    "05_smali": "65_smali",
}

SOCIAL = {
    "es": {
        "title": ["Gestor de archivos", "y editor de APK", "para Android"],
        "sub": "Doble panel · DEX/Smali · SMB, SFTP y WebDAV",
        "tag": "Código abierto · Sin anuncios",
        "shots": ["art/screenshots/05_smali.webp", "art/screenshots/02_drawer.webp"],
    },
    "en": {
        "title": ["File manager", "and APK editor", "for Android"],
        "sub": "Dual pane · DEX/Smali · SMB, SFTP and WebDAV",
        "tag": "Open source · No ads",
        "shots": ["art/screenshots/05_smali.webp", "web/screenshots/24_lang_en.webp"],
    },
}


def kb(path):
    print(f"{os.path.relpath(path, ROOT)}  {os.path.getsize(path) / 1024:.1f} KB")


def icons():
    art = Image.open(os.path.join(ROOT, "art/launcher_icon.png")).convert("RGBA")
    # The launcher icon keeps a wide margin; a 16 px tab icon cannot spare it.
    logo = art.crop(art.getchannel("A").getbbox())

    def square(size, fill=0.96, background=None):
        out = Image.new("RGBA", (size, size), background or (0, 0, 0, 0))
        side = round(size * fill)
        img = logo.resize((side, side), Image.LANCZOS)
        at = (size - side) // 2
        out.alpha_composite(img, (at, at))
        return out

    ico = os.path.join(WEB, "favicon.ico")
    square(48).save(ico, sizes=[(16, 16), (32, 32), (48, 48)], append_images=[square(16, 1), square(32, 1)])
    kb(ico)
    for name, img in {
        "icon-48.png": square(48),
        "icon-96.png": square(96),
        "icon-192.png": square(192),
        "icon-512.png": square(512),
        # Android cuts this one to a circle or a squircle: the logo stays in the safe area.
        "icon-maskable-512.png": square(512, 0.62, BG).convert("RGB"),
        # iOS paints transparency black and rounds the corners itself.
        "apple-touch-icon.png": square(180, 0.78, BG).convert("RGB"),
    }.items():
        path = os.path.join(ICONS, name)
        img.save(path, optimize=True)
        kb(path)


def shots():
    os.makedirs(os.path.join(WEB, "screenshots/hd"), exist_ok=True)
    for source, name in SHOTS.items():
        img = Image.open(os.path.join(ROOT, "art/screenshots", source + ".webp")).convert("RGB")
        for folder, width, quality in (("screenshots", 540, 80), ("screenshots/hd", img.width, 84)):
            out = img if width == img.width else img.resize((width, round(img.height * width / img.width)), Image.LANCZOS)
            path = os.path.join(WEB, folder, name + ".webp")
            out.save(path, "WEBP", quality=quality, method=6)
            kb(path)


def social(font_path):
    def font(size, bold=True):
        f = ImageFont.truetype(font_path, size)
        try:
            f.set_variation_by_name("ExtraBold" if bold else "SemiBold")
        except (OSError, ValueError):
            pass
        return f

    logo = Image.open(os.path.join(ROOT, "art/launcher_icon.png")).convert("RGBA")
    logo = logo.crop(logo.getchannel("A").getbbox())

    def phone(path, width):
        shot = Image.open(os.path.join(ROOT, path)).convert("RGB")
        shot = shot.resize((width, round(shot.height * width / shot.width)), Image.LANCZOS)
        pad, scale = 10, 4
        w, h = shot.width + 2 * pad, shot.height + 2 * pad
        frame = Image.new("RGBA", (w * scale, h * scale), (0, 0, 0, 0))
        ImageDraw.Draw(frame).rounded_rectangle((0, 0, w * scale - 1, h * scale - 1), 30 * scale, "#05070a", LINE, 2 * scale)
        frame = frame.resize((w, h), Image.LANCZOS)
        mask = Image.new("L", (shot.width * scale, shot.height * scale), 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, shot.width * scale - 1, shot.height * scale - 1), 21 * scale, 255)
        frame.paste(shot, (pad, pad), mask.resize(shot.size, Image.LANCZOS))
        return frame

    for lang, text in SOCIAL.items():
        img = Image.new("RGBA", (1200, 630), BG)
        # The page's green glow behind the phones.
        glow = Image.radial_gradient("L").resize((1100, 900)).point(lambda v: round(max(0, 178 - v) * 0.42))
        img.paste(Image.new("RGBA", glow.size, ACCENT), (360, -140), glow)
        back, front = phone(text["shots"][0], 232), phone(text["shots"][1], 262)
        img.alpha_composite(back, (690, 118))
        img.alpha_composite(front, (890, 44))
        d = ImageDraw.Draw(img)
        img.alpha_composite(logo.resize((84, 84), Image.LANCZOS), (64, 56))
        d.text((166, 98), "OpenManager", TEXT, font(44), anchor="lm")
        y = 186
        for line in text["title"]:
            d.text((62, y), line, TEXT, font(68), anchor="lt")
            y += 78
        size = 26
        while d.textlength(text["sub"], font(size, False)) > 600:
            size -= 1
        d.text((64, 446), text["sub"], MUTED, font(size, False), anchor="lt")
        f = font(27)
        w = d.textlength(text["tag"], f)
        d.rounded_rectangle((64, 508, 64 + w + 52, 566), 29, ACCENT)
        d.text((90, 537), text["tag"], "#06281c", f, anchor="lm")
        path = os.path.join(WEB, "icons", f"social-{lang}.jpg")
        img.convert("RGB").save(path, quality=86, optimize=True, progressive=True)
        kb(path)


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--font")
    font_file = args.parse_args().font
    icons()
    shots()
    if font_file:
        social(font_file)
