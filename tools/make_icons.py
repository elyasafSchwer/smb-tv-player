"""Generate the launcher icons and the Android TV banner.

Usage: python3 tools/make_icons.py app/src/main/res
Requires Pillow. The Hebrew banner text uses macOS's Arial Hebrew font.
"""
import sys
from PIL import Image, ImageDraw, ImageFont
out = sys.argv[1]
BG=(27,32,48); Y=(255,194,26); DARK=(16,19,26); W=(255,255,255)
S=4  # supersample

def tv(d, x, y, w, h):
    # screen
    r=int(h*0.12)
    d.rounded_rectangle([x, y, x+w, y+h*0.78], radius=r, fill=Y)
    # stand
    sx=x+w/2
    d.polygon([(sx-w*0.10, y+h*0.78), (sx+w*0.10, y+h*0.78), (sx+w*0.16, y+h*0.92), (sx-w*0.16, y+h*0.92)], fill=Y)
    d.rounded_rectangle([sx-w*0.26, y+h*0.90, sx+w*0.26, y+h], radius=int(h*0.04), fill=Y)
    # play triangle
    cy=y+h*0.39; ph=h*0.36
    px=sx-ph*0.32
    d.polygon([(px, cy-ph/2), (px, cy+ph/2), (px+ph*0.85, cy)], fill=DARK)
    # folder badge bottom-right of screen
    fx=x+w*0.70; fy=y+h*0.50; fw=w*0.36; fh=h*0.34
    d.rounded_rectangle([fx-6*S/4, fy-6*S/4, fx+fw+6*S/4, fy+fh+6*S/4], radius=int(fh*0.18), fill=BG)
    d.rounded_rectangle([fx, fy+fh*0.12, fx+fw*0.45, fy+fh*0.35], radius=int(fh*0.08), fill=W)
    d.rounded_rectangle([fx, fy+fh*0.24, fx+fw, fy+fh], radius=int(fh*0.12), fill=W)

def icon(size, path):
    im=Image.new("RGBA",(size*S,size*S),(0,0,0,0)); d=ImageDraw.Draw(im)
    d.rounded_rectangle([0,0,size*S-1,size*S-1], radius=int(size*S*0.2), fill=BG)
    m=size*S*0.16
    tv(d, m, m*1.05, size*S-2*m, size*S-2*m)
    im.resize((size,size), Image.LANCZOS).save(path)

def banner(path):
    w,h=640,360
    im=Image.new("RGBA",(w*S,h*S),BG+(255,)); d=ImageDraw.Draw(im)
    tv(d, 34*S, 92*S, 190*S, 176*S)
    font=ImageFont.truetype("/System/Library/Fonts/ArialHB.ttc", 74*S, index=1)
    lines=["סדרות","מהמחשב"]
    ys=[80*S, 182*S]
    for t,yy in zip(lines,ys):
        vis=t[::-1]  # Hebrew without bidi engine: reverse for visual order
        bb=d.textbbox((0,0),vis,font=font)
        tw=bb[2]-bb[0]
        d.text((w*S-40*S-tw, yy), vis, font=font, fill=W if t=="סדרות" else Y)
    im.resize((w,h), Image.LANCZOS).save(path)

import os
res=out
for dpi,sz in [("mdpi",48),("hdpi",72),("xhdpi",96),("xxhdpi",144),("xxxhdpi",192)]:
    os.makedirs(f"{res}/mipmap-{dpi}",exist_ok=True); icon(sz, f"{res}/mipmap-{dpi}/ic_launcher.png")
os.makedirs(f"{res}/drawable-xhdpi",exist_ok=True)
banner(f"{res}/drawable-xhdpi/banner.png")
