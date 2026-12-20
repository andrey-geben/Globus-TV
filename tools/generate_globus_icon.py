#!/usr/bin/env python3
"""Globus-TV standalone identity: neon globe + play mark, own adaptive/legacy icons and TV banner."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter, ImageFont
import math

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app/src/standalone/res"
DESIGN = ROOT / "design"
CYAN, VIOLET, TEAL = (56, 189, 248), (139, 124, 246), (45, 212, 191)
FONT = "C:/Windows/Fonts/seguibl.ttf"
REG = "C:/Windows/Fonts/seguisb.ttf"


def nav(w, h):
    img = Image.new("RGBA", (w, h)); pix = img.load()
    for y in range(h):
        for x in range(w):
            t = min(1, max(0, .48 * x / w + .48 * y / h))
            r = int(5 + 9 * t); g = int(19 + 13 * t); b = int(33 + 23 * t)
            pix[x, y] = (r, g, b, 255)
    return img


def mark(size, mono=False, transparent=False):
    s = 4; n = size * s
    im = Image.new("RGBA", (n, n), (0, 0, 0, 0)); d = ImageDraw.Draw(im)
    cx, cy, r = n * .5, n * .49, n * .222
    if not transparent and not mono:
        im.alpha_composite(nav(n, n))
    # Orbit: a single tilted luminous ellipse.
    if not mono:
        lay = Image.new("RGBA", (n, n), (0, 0, 0, 0)); ld = ImageDraw.Draw(lay)
        for k in range(15, 0, -1):
            ld.ellipse([cx-r*1.29-k, cy-r*.54-k, cx+r*1.29+k, cy+r*.72+k], outline=(86, 174, 255, 10 + k), width=max(1, s))
        lay = lay.rotate(-23, center=(cx, cy), resample=Image.Resampling.BICUBIC)
        im.alpha_composite(lay.filter(ImageFilter.GaussianBlur(s*.7)))
    # Atmosphere glow.
    if not mono:
        glow = Image.new("RGBA", (n, n), (0, 0, 0, 0)); gd = ImageDraw.Draw(glow)
        gd.ellipse([cx-r-6*s, cy-r-6*s, cx+r+6*s, cy+r+6*s], fill=(56,189,248,66))
        im.alpha_composite(glow.filter(ImageFilter.GaussianBlur(7*s)))
    # Glass sphere gradient with latitude stripes.
    sphere = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    for yy in range(int(cy-r), int(cy+r)+1):
        t = (yy-(cy-r)) / (2*r); c = (int(56-34*t), int(184-96*t), int(248-32*t), 255)
        ImageDraw.Draw(sphere).line([(cx-r, yy), (cx+r, yy)], fill=c)
    mask = Image.new("L", (n, n), 0); ImageDraw.Draw(mask).ellipse([cx-r, cy-r, cx+r, cy+r], fill=255)
    mask = Image.composite(sphere.getchannel("A"), Image.new("L", (n,n), 0), mask)
    ghost = Image.new("RGBA", (n,n), (0,0,0,0)); ghost.paste(sphere, (0,0), mask)
    if mono:
        # Outline + meridians + play cut-out are one white silhouette in system tint.
        d.ellipse([cx-r, cy-r, cx+r, cy+r], outline=(255,255,255,255), width=round(r*.10))
        for f in (.48,): d.ellipse([cx-r*f, cy-r, cx+r*f, cy+r], outline=(255,255,255,255), width=round(r*.055))
        for f in (-.45, .45): d.line([(cx-r*.91, cy+r*f), (cx+r*.91, cy+r*f)], fill=(255,255,255,255), width=round(r*.055))
        d.polygon([(cx-r*.28, cy-r*.43), (cx-r*.28, cy+r*.43), (cx+r*.48, cy)], fill=(255,255,255,255))
        return im.resize((size,size), Image.Resampling.LANCZOS)
    # Shade lower right and add meridians/latitudes inside sphere.
    shade = Image.new("RGBA", (n,n), (0,0,0,0)); sd=ImageDraw.Draw(shade)
    sd.pieslice([cx-r, cy-r, cx+r, cy+r], 12, 168, fill=(4,20,46,105))
    ghost = Image.alpha_composite(ghost, Image.composite(shade, Image.new("RGBA",(n,n),(0,0,0,0)), mask).filter(ImageFilter.GaussianBlur(s*7)))
    lines = Image.new("RGBA", (n,n), (0,0,0,0)); ld=ImageDraw.Draw(lines)
    for f in (-.68,-.34,0,.34,.68):
        half=math.sqrt(max(0,1-f*f))*r
        ld.ellipse([cx-half, cy+f*r-half*.16, cx+half, cy+f*r+half*.16], outline=(206,241,255,155), width=round(r*.022))
    for f in (.34,.68,1.0):
        ld.ellipse([cx-r*f, cy-r, cx+r*f, cy+r], outline=(206,241,255,145), width=round(r*.022))
    ghost = Image.alpha_composite(ghost, Image.composite(lines, Image.new("RGBA",(n,n),(0,0,0,0)), mask))
    im.alpha_composite(Image.composite(ghost, Image.new("RGBA",(n,n),(0,0,0,0)), mask))
    if not transparent:
        d=ImageDraw.Draw(im)
        for w,col in ((r*.10,(215,243,255,205)),(r*.042,(56,189,248,235))):
            d.ellipse([cx-r,cy-r,cx+r,cy+r], outline=col, width=max(1,round(w)))
        # Glassy highlight arc.
        d.arc([cx-r*1.03,cy-r*1.03,cx+r*1.03,cy+r*1.03], 205, 262, fill=(255,255,255,185), width=round(r*.045))
    # Play triangle with soft shadow.
    pts=[(cx-r*.28,cy-r*.43),(cx-r*.28,cy+r*.43),(cx+r*.50,cy)]
    sh=Image.new("RGBA",(n,n),(0,0,0,0)); ImageDraw.Draw(sh).polygon([(x+2*s,y+4*s) for x,y in pts],fill=(0,8,22,155))
    im.alpha_composite(sh.filter(ImageFilter.GaussianBlur(4*s)))
    d=ImageDraw.Draw(im); d.polygon(pts,fill=(244,250,255,255))
    d.line(pts+[pts[0]],fill=(244,250,255,255),width=max(1,round(r*.075)),joint="curve")
    return im.resize((size,size), Image.Resampling.LANCZOS)


def squircle(icon):
    size=icon.width; m=Image.new("L",(size,size),0); ImageDraw.Draw(m).rounded_rectangle([0,0,size-1,size-1],radius=round(size*.225),fill=255)
    out=Image.new("RGBA",(size,size),(0,0,0,0)); out.paste(icon,(0,0),m); return out


def banner():
    w,h=640,360; im=nav(w,h).convert("RGB"); d=ImageDraw.Draw(im)
    for x in range(w):
        t=x/(w-1); d.line([(x,0),(x,h)], fill=(int(6+8*t),int(21+13*t),int(37+18*t)))
    small=squircle(mark(190)); im.paste(small,(52,85),small)
    d=ImageDraw.Draw(im)
    d.rounded_rectangle([277,112,281,248],radius=2,fill=CYAN)
    d.text((306,99),"Globus-TV",font=ImageFont.truetype(FONT,67),fill=(244,250,255))
    d.text((311,190),"ТВОИ КАНАЛЫ · ТВОЙ ГЛОБУС",font=ImageFont.truetype(REG,19),fill=(125,211,252))
    d.text((311,232),"Плейлист провайдера · открытые каналы",font=ImageFont.truetype("C:/Windows/Fonts/segoeui.ttf",17),fill=(166,187,205))
    d.rounded_rectangle([1,1,w-2,h-2],radius=24,outline=(125,211,252,40),width=2)
    return im


def main():
    for p in (RES/"drawable-xxxhdpi", RES/"drawable-xhdpi"): p.mkdir(parents=True,exist_ok=True)
    full=mark(1024); full.save(RES/"drawable-xxxhdpi/ic_launcher_background.png",optimize=True)
    mark(432,transparent=True).save(RES/"drawable-xxxhdpi/ic_launcher_foreground.png",optimize=True)
    mark(432,mono=True,transparent=True).save(RES/"drawable-xxxhdpi/ic_launcher_monochrome.png",optimize=True)
    for bucket,sz in {"mdpi":48,"hdpi":72,"xhdpi":96,"xxhdpi":144,"xxxhdpi":192}.items():
        folder=RES/f"mipmap-{bucket}"; folder.mkdir(parents=True,exist_ok=True)
        icon=squircle(mark(sz))
        icon.save(folder/"ic_launcher.webp","WEBP",quality=100,method=6)
        # Round variant is drawn in a circular mask.
        m=Image.new("L",(sz,sz),0); ImageDraw.Draw(m).ellipse([0,0,sz-1,sz-1],fill=255)
        rnd=Image.new("RGBA",(sz,sz),(0,0,0,0)); rnd.paste(mark(sz), (0,0), m)
        rnd.save(folder/"ic_launcher_round.webp","WEBP",quality=100,method=6)
    b=banner(); b.save(RES/"drawable-xhdpi/tv_banner.png",optimize=True)
    DESIGN.mkdir(exist_ok=True)
    full=squircle(mark(1024)); full.save(DESIGN/"globus-tv-icon-1024.png",optimize=True)
    b.save(DESIGN/"globus-tv-banner-640x360.png",optimize=True)
    print("Globus-TV icon and banner generated")


if __name__=="__main__": main()
