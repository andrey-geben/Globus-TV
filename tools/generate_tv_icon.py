#!/usr/bin/env python3
"""Generate the unique VHS-Sat TV / AV app icon, Android resources and TV banner.

Design: a dark navy "air screen" with cyan -> violet neon TV contour, rounded
rabbit-ear antennas, a small stand and bold white AV letters inside the screen.
It is intentionally a TV set (not the camera/eye/shield of other VHS products).

Requires Pillow + numpy. Run from the vhssatclient-lite-lan project root:
    <venv-python> tools/generate_tv_icon.py
"""
from __future__ import annotations

import math
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app" / "src" / "main" / "res"
DESIGN = ROOT / "design"
FONT_BLACK = Path("C:/Windows/Fonts/seguibl.ttf")
FONT_BOLD = Path("C:/Windows/Fonts/seguisb.ttf")
FONT_REGULAR = Path("C:/Windows/Fonts/segoeui.ttf")

CYAN = (56, 189, 248)
VIOLET = (139, 124, 246)
TEAL = (45, 212, 191)


def _font(path: Path, size: int) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(str(path), size)


def _lerp(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


def background(width: int, height: int, supersample: int = 4, aspect: str = "icon") -> Image.Image:
    """Dark atmospheric gradient used by the icon and the TV banner."""
    w, h = width * supersample, height * supersample
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    u = xx / max(1, w - 1)
    v = yy / max(1, h - 1)
    # Deep midnight gradient: slightly teal at top-left, indigo at bottom-right.
    base = np.empty((h, w, 3), dtype=np.float32)
    top = np.array((5, 18, 29), dtype=np.float32)
    bottom = np.array((12, 16, 36), dtype=np.float32)
    t = np.clip(0.62 * u + 0.55 * v, 0, 1)
    for c in range(3):
        base[:, :, c] = top[c] + (bottom[c] - top[c]) * t

    def glow(cx, cy, rx, ry, color, strength):
        if aspect == "banner":
            cx = cx * 1.35
        d = ((u - cx) / rx) ** 2 + ((v - cy) / ry) ** 2
        a = np.exp(-d * 2.1) * strength
        for c in range(3):
            base[:, :, c] = base[:, :, c] * (1 - a) + color[c] * a

    glow(0.06, 0.03, 0.62, 0.60, CYAN, 0.34)
    glow(1.02, 1.02, 0.62, 0.66, VIOLET, 0.34)
    glow(0.10, 1.03, 0.42, 0.45, TEAL, 0.10)
    # Gentle vignette keeps edges premium and gives centre more contrast.
    rr = ((u - 0.5) * 1.15) ** 2 + ((v - 0.5) * 1.15) ** 2
    base *= (1.0 - 0.16 * np.clip(rr, 0, 1.5))[:, :, None]
    rgb = np.clip(base, 0, 255).astype(np.uint8)
    img = Image.fromarray(rgb, "RGB").resize((width, height), Image.Resampling.LANCZOS)
    return img.convert("RGBA")


def _emblem_mask(size: int, shape: str, ss: int = 4) -> Image.Image:
    """Return a supersampled mask: neon TV outline + antennas + stand."""
    n = size * ss
    img = Image.new("L", (n, n), 0)
    d = ImageDraw.Draw(img)

    def sc(v):
        return round(v * n / 512)

    # Rabbit-ear antenna rods with rounded caps.
    for p1, p2 in [((224, 184), (189, 119)), ((288, 184), (323, 119))]:
        d.line([sc(p1[0]), sc(p1[1]), sc(p2[0]), sc(p2[1])], fill=255, width=sc(15))
        for x, y in (p1, p2):
            r = sc(7.5)
            d.ellipse([sc(x) - r, sc(y) - r, sc(x) + r, sc(y) + r], fill=255)
    # Stand stem + foot.
    d.rounded_rectangle([sc(234), sc(363), sc(278), sc(390)], radius=sc(12), fill=255)
    d.rounded_rectangle([sc(186), sc(386), sc(326), sc(400)], radius=sc(7), fill=255)
    outer = Image.new("L", (n, n), 0)
    od = ImageDraw.Draw(outer)
    od.rounded_rectangle([sc(126), sc(179), sc(386), sc(371)], radius=sc(47), fill=255)
    inner = Image.new("L", (n, n), 0)
    idd = ImageDraw.Draw(inner)
    idd.rounded_rectangle([sc(141), sc(194), sc(371), sc(356)], radius=sc(33), fill=255)
    border = Image.fromarray(
        np.maximum(np.array(outer, dtype=np.int16) - np.array(inner, dtype=np.int16), 0).astype(np.uint8)
    )
    # Combine neon screen contour with antennas/stand (the screen interior stays clear).
    return Image.fromarray(np.maximum(np.array(img), np.array(border)))


def _gradient_layer(size: int, colors, diagonal=True, vertical=False) -> Image.Image:
    yy, xx = np.mgrid[0:size, 0:size].astype(np.float32)
    if vertical:
        t = yy / max(1, size - 1)
    elif diagonal:
        t = np.clip((xx + yy) / (2 * (size - 1)) * 1.14 - 0.07, 0, 1)
    else:
        t = xx / max(1, size - 1)
    a = np.array(colors[0], dtype=np.float32)
    b = np.array(colors[-1], dtype=np.float32)
    rgb = a[None, None, :] + (b - a)[None, None, :] * t[:, :, None]
    return Image.fromarray(np.clip(rgb, 0, 255).astype(np.uint8), "RGB").convert("RGBA")


def emblem(size: int, scale: float = 1.0, mono: bool = False) -> Image.Image:
    """Transparent 512-design-space layer with the neon TV and AV lettermark."""
    ss = 4
    work = size * ss
    # Draw in a 512*ss square, then scale/downsample so geometry stays identical.
    base_n = 512 * ss
    layer = Image.new("RGBA", (base_n, base_n), (0, 0, 0, 0))

    def paste_mask(mask, fill):
        if isinstance(fill, Image.Image):
            layer.paste(fill, (0, 0), mask)
        else:
            layer.paste(Image.new("RGBA", (base_n, base_n), fill), (0, 0), mask)

    outer = _emblem_mask(512, "outline", ss)
    inner_mask = Image.new("L", (base_n, base_n), 0)
    ImageDraw.Draw(inner_mask).rounded_rectangle(
        [round(141 * ss), round(194 * ss), round(371 * ss), round(356 * ss)],
        radius=round(33 * ss), fill=255,
    )
    if mono:
        paste_mask(outer, (255, 255, 255, 255))
    else:
        # Interior of the screen: dark glass with a teal -> violet sheen.
        glass_top = np.array((8, 30, 45), dtype=np.float32)
        glass_bottom = np.array((20, 19, 48), dtype=np.float32)
        yy, xx = np.mgrid[0:base_n, 0:base_n].astype(np.float32)
        yy /= base_n - 1
        xx /= base_n - 1
        tt = np.clip(yy * 1.1 + xx * 0.14, 0, 1)
        rgb = np.empty((base_n, base_n, 3), dtype=np.float32)
        for c in range(3):
            rgb[:, :, c] = glass_top[c] + (glass_bottom[c] - glass_top[c]) * tt
        # Soft screen reflection in the upper left.
        sheen = np.exp(-(((xx - 0.30) / 0.24) ** 2 + ((yy - 0.27) / 0.20) ** 2) * 2.2) * 0.23
        for c, col in enumerate(CYAN):
            rgb[:, :, c] = rgb[:, :, c] * (1 - sheen) + col * sheen
        glass = Image.fromarray(np.clip(rgb, 0, 255).astype(np.uint8), "RGB").convert("RGBA")
        paste_mask(inner_mask, glass)

        # Bright gradient contour, rods and stand.
        grad = _gradient_layer(base_n, [CYAN, (96, 165, 250), VIOLET])
        paste_mask(outer, grad)

    # Typography AV inside the glass. Draw at 4x and paste with alpha.
    text_mask = Image.new("L", (base_n, base_n), 0)
    td = ImageDraw.Draw(text_mask)
    font = _font(FONT_BLACK, round(136 * ss))
    a_w = td.textlength("A", font=font)
    v_w = td.textlength("V", font=font)
    gap = round(4 * ss)
    total = a_w + gap + v_w
    # Optical centre (Segoe UI Black cap-height sits above baseline centre).
    x = (base_n - total) / 2
    y = round(262 * ss) - round(5 * ss)
    td.text((x, y), "A", font=font, fill=255, anchor="lm")
    td.text((x + a_w + gap, y), "V", font=font, fill=255, anchor="lm")
    if mono:
        paste_mask(text_mask, (255, 255, 255, 255))
    else:
        # Subtle shadow + cool white vertical gradient for crisp depth.
        shadow = Image.new("RGBA", (base_n, base_n), (0, 0, 0, 0))
        sh = text_mask.filter(ImageFilter.GaussianBlur(round(4 * ss)))
        shadow.paste((0, 0, 0, 150), (0, round(5 * ss)), sh)
        layer.alpha_composite(shadow)
        text_grad = _gradient_layer(base_n, [(255, 255, 255), (218, 237, 255)], vertical=True)
        paste_mask(text_mask, text_grad)

    if mono:
        return layer.resize((size, size), Image.Resampling.LANCZOS)

    # Soft neon halo outside the emblem (keep it tight so small sizes stay crisp).
    alpha = layer.getchannel("A")
    halo = Image.new("RGBA", (base_n, base_n), (0, 0, 0, 0))
    halo.paste((90, 180, 255, 76), mask=alpha)
    halo = halo.filter(ImageFilter.GaussianBlur(round(11 * ss)))
    result = Image.alpha_composite(halo, layer)

    # Scale around centre in design space; supersampling done at 4x.
    if abs(scale - 1.0) > 1e-6:
        # Resize entire emblem inside same canvas around its centre.
        bbox = result.getbbox()
        cropped = result.crop(bbox)
        w = round(cropped.width * scale)
        h = round(cropped.height * scale)
        cropped = cropped.resize((max(1, w), max(1, h)), Image.Resampling.LANCZOS)
        scaled = Image.new("RGBA", (base_n, base_n), (0, 0, 0, 0))
        scaled.alpha_composite(cropped, ((base_n - cropped.width) // 2, (base_n - cropped.height) // 2))
        result = scaled
    return result.resize((size, size), Image.Resampling.LANCZOS)


def _squircle_mask(size: int, pad: int = 0, round_circle: bool = False, ss: int = 4) -> Image.Image:
    n = size * ss
    m = Image.new("L", (n, n), 0)
    d = ImageDraw.Draw(m)
    p = round(pad * n / size)
    if round_circle:
        d.ellipse([p, p, n - p - 1, n - p - 1], fill=255)
    else:
        d.rounded_rectangle([p, p, n - p - 1, n - p - 1], radius=round(n * 0.225), fill=255)
    return m.resize((size, size), Image.Resampling.LANCZOS)


def legacy_icon(size: int, circle: bool = False) -> Image.Image:
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    bg = background(size, size)
    e = emblem(size, scale=1.055 if not circle else 0.98)
    canvas.alpha_composite(e)
    canvas = Image.alpha_composite(bg, canvas)
    # Fine top glass highlight for the rounded icon edge.
    if not circle:
        hi = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        hd = ImageDraw.Draw(hi)
        p = max(1, round(size * 0.017))
        hd.rounded_rectangle([p, p, size - p - 1, size - p - 1], radius=round(size * 0.214),
                             outline=(255, 255, 255, 38), width=max(1, round(size * 0.012)))
        hi = hi.filter(ImageFilter.GaussianBlur(max(0.4, size * 0.0013)))
        canvas = Image.alpha_composite(canvas, hi)
    mask = _squircle_mask(size, round_circle=circle)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(canvas, mask=mask)
    return out


def tracked_text(draw: ImageDraw.ImageDraw, xy, text, font, fill, tracking=0):
    x, y = xy
    for ch in text:
        draw.text((x, y), ch, font=font, fill=fill)
        x += draw.textlength(ch, font=font) + tracking
    return x


def banner() -> Image.Image:
    width, height = 640, 360
    bg = background(width, height, supersample=3, aspect="banner")
    # Miniature of the app icon as the emblem tile.
    icon = legacy_icon(190)
    layer = Image.new("RGBA", (width, height), (0, 0, 0, 0))
    # soft lifted tile shadow
    sh = Image.new("RGBA", (width, height), (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle([47, 91, 247, 291], radius=46, fill=(0, 0, 0, 150))
    sh = sh.filter(ImageFilter.GaussianBlur(16))
    bg = Image.alpha_composite(bg, sh)
    layer.alpha_composite(icon, (52, 85))
    # subtle vertical separator / bright accent line
    d = ImageDraw.Draw(layer)
    d.rounded_rectangle([277, 113, 281, 247], radius=2, fill=(56, 189, 248, 210))
    title_font = _font(FONT_BLACK, 70)
    d.text((305, 99), "VHS-Sat", font=title_font, fill=(244, 250, 255, 255))
    sub_font = _font(FONT_BOLD, 20)
    tracked_text(d, (309, 189), "ДОМАШНЕЕ ТЕЛЕВИДЕНИЕ", sub_font, (125, 211, 252, 255), tracking=2.35)
    tag_font = _font(FONT_REGULAR, 17)
    d.text((309, 234), "Эфир  •  видео из папок  •  камеры", font=tag_font, fill=(166, 187, 205, 255))
    out = Image.alpha_composite(bg, layer)
    # fine inner border for the rounded TV banner look
    glass = Image.new("RGBA", (width, height), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glass)
    gd.rounded_rectangle([1, 1, width - 2, height - 2], radius=24, outline=(125, 211, 252, 38), width=2)
    return Image.alpha_composite(out, glass).convert("RGB")


def preview_sheet() -> Image.Image:
    # Show master + realistic launcher masks on both dark and light surfaces.
    W, H = 1200, 690
    sheet = Image.new("RGB", (W, H), (238, 242, 247))
    d = ImageDraw.Draw(sheet)
    title = _font(FONT_BLACK, 32)
    small = _font(FONT_BOLD, 18)
    d.text((50, 34), "VHS-Sat TV — иконка приложения", font=title, fill=(19, 42, 61))
    d.text((50, 82), "Тёмный эфирный экран · AV · cyan → violet · уникальный знак для ТВ-приложения", font=small, fill=(84, 108, 124))
    master = legacy_icon(512)
    shadow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle([64, 165, 526, 627], radius=104, fill=(0, 0, 0, 90))
    shadow = shadow.filter(ImageFilter.GaussianBlur(22))
    sheet = Image.alpha_composite(sheet.convert("RGBA"), shadow).convert("RGB")
    sheet.paste(master, (48, 140), master)
    # right card dark
    card = Image.new("RGBA", (610, 500), (0, 0, 0, 0))
    cd = ImageDraw.Draw(card)
    cd.rounded_rectangle([0, 0, 589, 489], radius=28, fill=(13, 28, 42, 255))
    sheet.paste(card.convert("RGB"), (584, 140), card.getchannel("A"))
    d = ImageDraw.Draw(sheet)
    d.text((614, 165), "В размерах лаунчера", font=_font(FONT_BOLD, 24), fill=(232, 242, 250))
    # row of adaptive icon circle and squircle previews
    prev = legacy_icon(192)
    sheet.paste(prev, (620, 225), prev)
    prev2 = legacy_icon(192, circle=True)
    sheet.paste(prev2, (830, 225), prev2)
    small_icons = [legacy_icon(s) for s in (96, 72, 48)]
    x = 630
    for ic in small_icons:
        sheet.paste(ic, (x, 456 + (96 - ic.height)), ic)
        x += ic.width + 24
    d = ImageDraw.Draw(sheet)
    d.text((636, 590), "192 px · 96 · 72 · 48", font=_font(FONT_REGULAR, 17), fill=(131, 153, 172))
    return sheet


def main():
    DESIGN.mkdir(parents=True, exist_ok=True)
    # --- adaptive icon layers (108dp; 432px = xxxhdpi density 4x) ---
    dr = RES / "drawable-xxxhdpi"
    dr.mkdir(parents=True, exist_ok=True)
    background(432, 432, supersample=4).save(dr / "ic_launcher_background.png", optimize=True)
    emblem(432, scale=0.95).save(dr / "ic_launcher_foreground.png", optimize=True)
    emblem(432, scale=0.95, mono=True).save(dr / "ic_launcher_monochrome.png", optimize=True)

    # --- legacy launcher icons in all densities ---
    densities = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for bucket, sz in densities.items():
        folder = RES / f"mipmap-{bucket}"
        icon = legacy_icon(sz)
        rnd = legacy_icon(sz, circle=True)
        icon.save(folder / "ic_launcher.webp", "WEBP", quality=100, method=6)
        rnd.save(folder / "ic_launcher_round.webp", "WEBP", quality=100, method=6)

    # --- Android TV landscape banner: 320x180dp at xhdpi = 640x360 ---
    bx = RES / "drawable-xhdpi"
    bx.mkdir(parents=True, exist_ok=True)
    bimg = banner()
    bimg.save(bx / "tv_banner.png", optimize=True)
    DESIGN.mkdir(parents=True, exist_ok=True)
    bimg.save(DESIGN / "tv-banner-640x360.png", optimize=True)

    # master 1024 for docs / stores
    master = legacy_icon(1024)
    master.save(DESIGN / "app-icon-1024.png", optimize=True)
    preview = preview_sheet()
    design_out = ROOT.parent / "vhs-sat-lite-deploy"
    master.save(design_out / "tv-app-icon-1024.png", optimize=True)
    bimg.save(design_out / "tv-app-banner-640x360.png", optimize=True)
    preview.save(design_out / "tv-app-icon-preview.png", optimize=True)
    print("generated icon resources in", RES)
    print("design files in", DESIGN, "and", design_out)


if __name__ == "__main__":
    main()
