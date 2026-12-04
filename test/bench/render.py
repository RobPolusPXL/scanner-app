# Synthetische "camerabeelden" van vensterbrieven zoals de app ze uitsnijdt (kader), met glans, schaduw, blur, ruis, JPEG.
import json, random, math, io
from PIL import Image, ImageDraw, ImageFont, ImageFilter, ImageChops
import numpy as np
random.seed(11); np.random.seed(11)
FONTS = ["/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf",
 "/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf", "/usr/share/fonts/truetype/crosextra/Carlito-Regular.ttf",
 "/usr/share/fonts/truetype/crosextra/Caladea-Regular.ttf", "/usr/share/fonts/truetype/google-fonts/ofl/firasans/FiraSans-Regular.ttf",
 "/usr/share/fonts/truetype/liberation/LiberationMono-Regular.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
 "/usr/share/fonts/truetype/dejavu/DejaVuSansCondensed.ttf"]
W, H = 929, 504          # uitsnede in camerapixels
OUT_W, OUT_H = 1394, 756 # zoals de app hem opschaalt (x1.5)
addrs = json.load(open("addresses.json"))
meta = []
LEVELS = {"licht": (0.30, 0.6), "matig": (0.55, 0.9), "zwaar": (0.78, 1.3)}
for a in addrs:
    for lvl, (glare, blur) in LEVELS.items():
        S = 2
        bgc = random.choice([(240, 238, 232), (246, 246, 244), (228, 230, 234), (236, 228, 214)])
        im = Image.new("RGB", (W*S, H*S), bgc)
        d = ImageDraw.Draw(im)
        font = random.choice(FONTS)
        fs = random.randint(30, 44) * S
        f = ImageFont.truetype(font, fs)
        caps = random.random() < 0.25
        lines = [l.upper() if caps else l for l in a["lines"]]
        lh = int(fs * 1.28)
        tw = max(d.textlength(l, font=f) for l in lines)
        th = lh * len(lines)
        x = random.randint(int(0.06*W*S), max(int(0.06*W*S)+1, int(W*S - tw - 0.06*W*S)))
        y = random.randint(int(0.10*H*S), max(int(0.10*H*S)+1, int(H*S - th - 0.08*H*S)))
        # venster: iets andere tint + rand
        wx0, wy0, wx1, wy1 = x - 40*S, y - 30*S, x + tw + 50*S, y + th + 25*S
        paper = tuple(min(255, c + random.randint(2, 10)) for c in bgc)
        d.rounded_rectangle([wx0, wy0, wx1, wy1], radius=18*S, fill=paper, outline=tuple(c-25 for c in bgc), width=2*S)
        ink = random.choice([(20, 20, 25), (40, 40, 45), (60, 60, 70)])
        for i, l in enumerate(lines):
            d.text((x, y + i*lh), l, font=f, fill=ink)
        im = im.rotate(random.uniform(-4, 4), resample=Image.BICUBIC, expand=False, fillcolor=bgc)
        im = im.resize((W, H), Image.LANCZOS)
        arr = np.asarray(im).astype(np.float32) / 255.0
        yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
        # ongelijke belichting / schaduw van hand of lamp
        gx, gy = random.uniform(-1, 1), random.uniform(-1, 1)
        illum = 1.0 - random.uniform(0.10, 0.35) * np.clip((gx*(xx/W-0.5) + gy*(yy/H-0.5)) + 0.5, 0, 1)
        arr *= illum[..., None]
        # glans op het venster: schuine band + ovale vlek, deels over de tekst
        cx, cy = random.uniform(wx0/S, wx1/S), random.uniform(wy0/S, wy1/S)
        ang = math.radians(random.uniform(20, 70))
        u = (xx - cx) * math.cos(ang) + (yy - cy) * math.sin(ang)
        v = -(xx - cx) * math.sin(ang) + (yy - cy) * math.cos(ang)
        band = np.exp(-(u / random.uniform(30, 70))**2) * np.exp(-(v / random.uniform(150, 350))**2)
        blob = np.exp(-(((xx - cx - random.uniform(-80, 80)) / random.uniform(60, 120))**2 + ((yy - cy) / random.uniform(40, 80))**2))
        g = np.clip(glare * np.maximum(band, 0.8 * blob), 0, 0.97)
        inwin = ((xx > wx0/S) & (xx < wx1/S) & (yy > wy0/S) & (yy < wy1/S)).astype(np.float32)
        g *= (0.25 + 0.75 * inwin)
        arr = arr * (1 - g[..., None]) + g[..., None] * 1.0
        arr += np.random.normal(0, 0.02, arr.shape)
        im = Image.fromarray((np.clip(arr, 0, 1) * 255).astype(np.uint8))
        im = im.filter(ImageFilter.GaussianBlur(blur))
        buf = io.BytesIO(); im.save(buf, "JPEG", quality=random.randint(55, 80)); buf.seek(0)
        im = Image.open(buf).convert("RGB").resize((OUT_W, OUT_H), Image.BILINEAR)
        name = f"img/{a['id']:02d}-{lvl}.png"
        im.save(name)
        meta.append({"file": name, "level": lvl, "round": a["round"], "street": a["street"], "number": a["number"], "font": font.split("/")[-1]})
json.dump(meta, open("meta.json", "w"), indent=1)
print(len(meta))
