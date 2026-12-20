#!/usr/bin/env python3
"""Original painted backgrounds for Globus-TV ambient clips (birch grove, conifer forest).
No third-party photos: layered gradients, translucent foliage, tree silhouettes and mist.
Run with Pillow + numpy; animate gently with ffmpeg zoompan, add synthesized wind.
"""
from pathlib import Path
import math, random
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

W, H = 1920, 1080


def gradient(*stops):
    a = np.zeros((H, W, 3), np.float32)
    t = np.linspace(0, len(stops) - 1, H)
    for c in range(3):
        a[:, :, c] = np.interp(t, range(len(stops)), [s[c] for s in stops])[:, None]
    return Image.fromarray(np.uint8(np.clip(a, 0, 255)), "RGB").convert("RGBA")


def glow(base, cx, cy, radius, color, strength):
    y, x = np.mgrid[0:H, 0:W]
    d = np.sqrt((x - cx) ** 2 + (y - cy) ** 2) / radius
    a = np.uint8(np.clip((1 - d) ** 2 * strength * 255, 0, 255))
    layer = Image.new("RGBA", (W, H), color + (0,))
    layer.putalpha(Image.fromarray(a))
    base.alpha_composite(layer)


def finish(base, layers):
    for layer, blur in layers:
        base.alpha_composite(layer.filter(ImageFilter.GaussianBlur(blur)) if blur else layer)


def birch(path):
    random.seed(71)
    base = gradient((218, 235, 229), (224, 232, 213), (115, 163, 132))
    glow(base, 380, 140, 950, (255, 244, 205), .34)  # soft dawn
    glow(base, 1500, 660, 700, (197, 230, 174), .18)
    # Distant sunlit foliage, diffused.
    far = Image.new("RGBA", (W, H), (0, 0, 0, 0)); d = ImageDraw.Draw(far)
    for _ in range(80):
        x, y = random.randint(-100, W + 100), random.randint(-100, 380)
        rx, ry = random.randint(90, 240), random.randint(60, 170)
        d.ellipse((x-rx, y-ry, x+rx, y+ry), fill=random.choice([(126,175,130,75),(166,201,140,80),(212,227,161,75),(93,150,125,70)]))
    base.alpha_composite(far.filter(ImageFilter.GaussianBlur(26)))
    # Slender distant birches, almost dissolved in haze.
    far_t = Image.new("RGBA", (W, H), (0, 0, 0, 0)); d = ImageDraw.Draw(far_t)
    for _ in range(24):
        x = random.randint(-40, W + 30); w = random.randint(9, 22); lean = random.uniform(-45, 40)
        d.polygon([(x-w, H), (x+w, H), (x+w*.52+lean, 170), (x-w*.52+lean, 170)], fill=(229,232,213,random.randint(65,115)))
    base.alpha_composite(far_t.filter(ImageFilter.GaussianBlur(3)))
    # Sun shafts through the canopy.
    rays = Image.new("RGBA", (W, H), (0, 0, 0, 0)); d = ImageDraw.Draw(rays)
    for x, w, a in [(250,90,20),(480,55,17),(1220,70,15),(1480,120,18),(1720,45,16)]:
        d.polygon([(x,0),(x+w,0),(x+w+250,H),(x+150,H)], fill=(255,245,194,a))
    base.alpha_composite(rays.filter(ImageFilter.GaussianBlur(30)))
    # Main birch trunks with lenticels and cool shadow side.
    trunks = Image.new("RGBA", (W, H), (0, 0, 0, 0)); d = ImageDraw.Draw(trunks)
    positions = [170, 485, 785, 1080, 1400, 1680, 1875]
    for idx, x in enumerate(positions):
        w = [68, 88, 58, 72, 96, 56, 73][idx]; lean = [-62, -22, -35, 12, -30, 48, -26][idx]
        top = 35 + (idx * 37) % 210
        left = [(x-w, H), (x+w, H), (x+w*.46+lean, top), (x-w*.38+lean, top)]
        d.polygon(left, fill=(232,229,216,238))
        # cooler shaded right edge
        d.polygon([(x+w*.20, H), (x+w, H), (x+w*.46+lean, top), (x+w*.08+lean, top)], fill=(190,199,187,150))
        for j in range(32):
            fy = random.uniform(max(top+30, 120), H-15); t = (fy-H)/(top-H)
            cx = x + lean*t + random.uniform(-w*.7, w*.7); markw = random.uniform(7, w*.55); markh = random.uniform(2.2, 6)
            d.ellipse((cx-markw/2, fy-markh/2, cx+markw/2, fy+markh/2), fill=random.choice([(45,53,49,150),(62,66,56,130),(104,104,89,120)]))
            if j % 5 == 0:
                d.line((cx-markw*.5, fy+5, cx+markw*.7, fy+3), fill=(67,68,60,120), width=2)
        # Fine branches.
        for j in range(4):
            sy = top + random.randint(40, 260); ex = x + lean + random.choice([-1,1])*random.randint(120,260); ey = sy-random.randint(50,160)
            d.line((x+lean*.7, sy, (x+ex)/2, sy-20, ex, ey), fill=(85,77,65,145), width=max(2, w//17))
    base.alpha_composite(trunks)
    # Near leaves, translucent and softly blurred; a few catch golden light.
    leaves = Image.new("RGBA", (W, H), (0, 0, 0, 0)); d = ImageDraw.Draw(leaves)
    for _ in range(180):
        x=random.randint(-50,W+50); y=random.randint(-40,390); rx=random.randint(22,82); ry=random.randint(12,50)
        col=random.choice([(42,105,72,110),(66,130,82,120),(114,161,96,105),(180,195,111,95),(151,175,112,95)])
        d.ellipse((x-rx,y-ry,x+rx,y+ry),fill=col)
    finish(base,[(leaves,4)])
    # Drifting pollen sparks.
    spark=Image.new("RGBA",(W,H),(0,0,0,0)); d=ImageDraw.Draw(spark)
    for _ in range(60):
        x=random.randrange(W); y=random.randrange(100,H); r=random.choice([1,1,2,2,3]); d.ellipse((x-r,y-r,x+r,y+r),fill=(255,242,185,random.randint(55,140)))
    finish(base,[(spark,0)])
    base.convert("RGB").save(path)


def conifer(path):
    random.seed(123)
    base = gradient((14, 39, 53), (17, 55, 58), (7, 28, 33))
    glow(base, 690, 190, 860, (158, 203, 191), .23)
    glow(base, 1380, 340, 600, (193, 225, 204), .10)
    # Soft shafts of misty light.
    rays=Image.new("RGBA",(W,H),(0,0,0,0)); d=ImageDraw.Draw(rays)
    for x,w,a in [(420,75,22),(650,120,23),(990,65,16),(1260,95,15)]:
        d.polygon([(x,0),(x+w,0),(x+w+180,H),(x+80,H)],fill=(192,231,213,a))
    base.alpha_composite(rays.filter(ImageFilter.GaussianBlur(34)))
    # Four depth planes of spruce and fir silhouettes, fog lightens far ones.
    for layer,(base_y,height,color,blur,n) in enumerate([(730,410,(61,104,109,135),7,34),(800,520,(29,79,82,175),4,27),(870,650,(15,58,61,225),1,23),(980,760,(7,38,42,246),0,18)]):
        im=Image.new("RGBA",(W,H),(0,0,0,0)); d=ImageDraw.Draw(im)
        for k in range(n):
            x=random.uniform(-100,W+100); h=random.uniform(height*.58,height); top=base_y-random.uniform(.15,.45)*h
            w=h*random.uniform(.20,.31)
            # Narrow spire with tiered drooping skirts.
            pts=[(x,top),(x+w*.09,top+h*.14)]
            tiers=random.randint(6,9)
            for t in range(tiers):
                q=(t+1)/tiers; half=w*q*.50*(1+random.uniform(-.12,.12)); yy=top+h*(.14+.72*q)
                pts += [(x+half, yy), (x+half*.52, yy+h*.035)]
            pts += [(x+w*.09,top+h*.90),(x+w*.065,base_y),(x-w*.065,base_y),(x-w*.09,top+h*.90)]
            for t in reversed(range(tiers)):
                q=(t+1)/tiers; half=w*q*.50; yy=top+h*(.14+.72*q)
                pts += [(x-half*.52, yy+h*.035),(x-half, yy)]
            d.polygon(pts,fill=color)
            # thin pale top highlight on some crowns
            if layer<2: d.line((x,top,x+w*.06,top+h*.11),fill=(126,167,163,50),width=2)
        base.alpha_composite(im.filter(ImageFilter.GaussianBlur(blur)) if blur else im)
    # Low mist ribbons between trunks.
    mist=Image.new("RGBA",(W,H),(0,0,0,0)); d=ImageDraw.Draw(mist)
    for _ in range(24):
        x=random.randint(-200,W+200); y=random.randint(600,1000); rx=random.randint(170,480); ry=random.randint(20,70)
        d.ellipse((x-rx,y-ry,x+rx,y+ry),fill=(164,211,201,random.randint(8,22)))
    finish(base,[(mist,28)])
    # Fireflies / resin-gold motes in cool air.
    spark=Image.new("RGBA",(W,H),(0,0,0,0)); d=ImageDraw.Draw(spark)
    for _ in range(46):
        x=random.randrange(W); y=random.randint(120,970); r=random.choice([1,2,2,3]); d.ellipse((x-r,y-r,x+r,y+r),fill=(225,224,161,random.randint(45,125)))
    finish(base,[(spark,0)])
    base.convert("RGB").save(path)


if __name__ == "__main__":
    import sys
    out=Path(sys.argv[1] if len(sys.argv)>1 else "."); out.mkdir(parents=True,exist_ok=True)
    birch(out/"birch_grove_art.png"); conifer(out/"conifer_forest_art.png")
    print("painted ambient backgrounds written to",out)
