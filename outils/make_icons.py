#!/usr/bin/env python3
"""Génère les icônes PWA du portail Camera Famille Zakia (aucune dépendance hors Pillow)."""
from PIL import Image, ImageDraw

OUT = "/home/mned/camera-famille-zakia/web/icons"
S = 1024


def gradient(size=S, top=(26, 35, 126), bottom=(63, 116, 246)):
    strip = Image.new("RGB", (1, size))
    d = ImageDraw.Draw(strip)
    for y in range(size):
        t = y / max(1, size - 1)
        d.point((0, y), tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)))
    return strip.resize((size, size))


def glyph(size=S):
    """Caméra blanche sur fond transparent, centrée dans une zone sûre."""
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    # corps de la caméra
    d.rounded_rectangle((200, 360, 824, 740), radius=90, fill=(255, 255, 255, 255))
    # bossage supérieur (viseur)
    d.rounded_rectangle((390, 292, 660, 400), radius=48, fill=(255, 255, 255, 255))
    # objectif
    d.ellipse((362, 400, 662, 700), fill=(16, 24, 74, 255))       # bague sombre
    d.ellipse((392, 430, 632, 670), fill=(63, 116, 246, 255))     # verre bleu
    d.ellipse((427, 465, 597, 635), fill=(11, 15, 23, 255))       # pupille
    d.ellipse((455, 492, 505, 542), fill=(255, 255, 255, 235))    # reflet
    # LED d'enregistrement
    d.ellipse((744, 412, 788, 456), fill=(255, 82, 82, 255))
    return img


def make(any_size, maskable=False):
    base = gradient()
    g = glyph()
    if maskable:
        g = g.resize((int(S * 0.84), int(S * 0.84)), Image.LANCZOS)
        off = (S - g.width) // 2
        base.paste(g, (off, off), g)
    else:
        base.paste(g, (0, 0), g)
    return base.resize((any_size, any_size), Image.LANCZOS)


if __name__ == "__main__":
    import os
    os.makedirs(OUT, exist_ok=True)
    make(1024).save(f"{OUT}/icon-1024.png")
    make(512).save(f"{OUT}/icon-512.png")
    make(192).save(f"{OUT}/icon-192.png")
    make(180).save(f"{OUT}/icon-180.png")
    make(512, maskable=True).save(f"{OUT}/icon-maskable-512.png")
    make(32).save(f"{OUT}/favicon-32.png")
    print("Icônes générées dans", OUT)
