"""ARION branded Telegram promo poster renderer (stdlib-only PNG)."""
from __future__ import annotations

import math
import struct
import unicodedata
import zlib


W, H = 900, 1200

_FONT = {
    "A":("01110","10001","10001","11111","10001","10001","10001"),
    "B":("11110","10001","10001","11110","10001","10001","11110"),
    "C":("01111","10000","10000","10000","10000","10000","01111"),
    "D":("11110","10001","10001","10001","10001","10001","11110"),
    "E":("11111","10000","10000","11110","10000","10000","11111"),
    "F":("11111","10000","10000","11110","10000","10000","10000"),
    "G":("01111","10000","10000","10111","10001","10001","01111"),
    "H":("10001","10001","10001","11111","10001","10001","10001"),
    "I":("11111","00100","00100","00100","00100","00100","11111"),
    "J":("00111","00010","00010","00010","10010","10010","01100"),
    "K":("10001","10010","10100","11000","10100","10010","10001"),
    "L":("10000","10000","10000","10000","10000","10000","11111"),
    "M":("10001","11011","10101","10101","10001","10001","10001"),
    "N":("10001","11001","10101","10011","10001","10001","10001"),
    "O":("01110","10001","10001","10001","10001","10001","01110"),
    "P":("11110","10001","10001","11110","10000","10000","10000"),
    "Q":("01110","10001","10001","10001","10101","10010","01101"),
    "R":("11110","10001","10001","11110","10100","10010","10001"),
    "S":("01111","10000","10000","01110","00001","00001","11110"),
    "T":("11111","00100","00100","00100","00100","00100","00100"),
    "U":("10001","10001","10001","10001","10001","10001","01110"),
    "V":("10001","10001","10001","10001","10001","01010","00100"),
    "W":("10001","10001","10001","10101","10101","10101","01010"),
    "X":("10001","10001","01010","00100","01010","10001","10001"),
    "Y":("10001","10001","01010","00100","00100","00100","00100"),
    "Z":("11111","00001","00010","00100","01000","10000","11111"),
    "0":("01110","10001","10011","10101","11001","10001","01110"),
    "1":("00100","01100","00100","00100","00100","00100","01110"),
    "2":("01110","10001","00001","00010","00100","01000","11111"),
    "3":("11110","00001","00001","01110","00001","00001","11110"),
    "4":("00010","00110","01010","10010","11111","00010","00010"),
    "5":("11111","10000","10000","11110","00001","00001","11110"),
    "6":("01110","10000","10000","11110","10001","10001","01110"),
    "7":("11111","00001","00010","00100","01000","01000","01000"),
    "8":("01110","10001","10001","01110","10001","10001","01110"),
    "9":("01110","10001","10001","01111","00001","00001","01110"),
    ":":("00000","00100","00100","00000","00100","00100","00000"),
    ".":("00000","00000","00000","00000","00000","00100","00100"),
    "-":("00000","00000","00000","11111","00000","00000","00000"),
    "/":("00001","00010","00010","00100","01000","01000","10000"),
    "@":("01110","10001","10111","10101","10111","10000","01111"),
    "'":("00100","00100","00000","00000","00000","00000","00000"),
    "+":("00000","00100","00100","11111","00100","00100","00000"),
}

def _ascii(value: str) -> str:
    value = value.replace("O‘", "O'").replace("o‘", "o'").replace("G‘", "G'").replace("g‘", "g'")
    value = value.replace("’", "'").replace("‘", "'").replace("ʻ", "'")
    return unicodedata.normalize("NFKD", value).encode("ascii", "ignore").decode().upper()

class _Canvas:
    def __init__(self):
        self.p = bytearray(W * H * 3)
        for y in range(H):
            for x in range(W):
                t = y / H
                glow = max(0.0, 1.0 - math.sqrt(((x-700)/650)**2 + ((y-170)/520)**2))
                r = int(5 + 4*t + 3*glow)
                g = int(13 + 13*t + 25*glow)
                b = int(30 + 27*t + 55*glow)
                k = (y*W+x)*3
                self.p[k:k+3] = bytes((r,g,b))

    def pixel(self, x, y, color):
        if 0 <= x < W and 0 <= y < H:
            k=(y*W+x)*3
            self.p[k:k+3]=bytes(color)

    def rect(self, x1,y1,x2,y2,color):
        x1=max(0,int(x1)); x2=min(W,int(x2)); y1=max(0,int(y1)); y2=min(H,int(y2))
        if x2<=x1 or y2<=y1: return
        row=bytes(color)*(x2-x1)
        for y in range(y1,y2):
            k=(y*W+x1)*3
            self.p[k:k+len(row)]=row

    def circle(self,cx,cy,r,color,width=1):
        r2=r*r; inner=max(0,r-width); i2=inner*inner
        for y in range(max(0,cy-r),min(H,cy+r+1)):
            dy=y-cy
            for x in range(max(0,cx-r),min(W,cx+r+1)):
                d=(x-cx)**2+dy*dy
                if i2<=d<=r2: self.pixel(x,y,color)

    def line(self,x1,y1,x2,y2,color,width=2):
        steps=max(abs(x2-x1),abs(y2-y1),1)
        for i in range(steps+1):
            x=round(x1+(x2-x1)*i/steps); y=round(y1+(y2-y1)*i/steps)
            self.rect(x-width//2,y-width//2,x+width//2+1,y+width//2+1,color)

    def text_width(self,s,scale):
        return max(0,len(s)*(6*scale)-scale)

    def text(self,s,y,scale,color,center=True):
        s=_ascii(s); x=(W-self.text_width(s,scale))//2 if center else 60
        for ch in s:
            glyph=_FONT.get(ch)
            if glyph:
                for gy,row in enumerate(glyph):
                    for gx,v in enumerate(row):
                        if v=="1":
                            self.rect(x+gx*scale,y+gy*scale,x+(gx+1)*scale,y+(gy+1)*scale,color)
            x += 6*scale

    def png(self):
        raw=b"".join(b"\x00"+bytes(self.p[y*W*3:(y+1)*W*3]) for y in range(H))
        def chunk(tag,data):
            return struct.pack(">I",len(data))+tag+data+struct.pack(">I",zlib.crc32(tag+data)&0xffffffff)
        return (b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">2I5B",W,H,8,2,0,0,0))
                +chunk(b"IDAT",zlib.compress(raw,6))+chunk(b"IEND",b""))

def build_arion_promo_png() -> bytes:
    c=_Canvas()
    # Technical orbital background.
    for r in (250,330,410,490):
        c.circle(760,250,r,(20,65,105),2)
    c.line(60,80,260,80,(39,174,226),3)
    c.line(640,1120,840,1120,(39,174,226),3)
    # Brand monogram: angular metallic A with cyan inner stroke.
    c.line(450,105,355,300,(155,208,232),18)
    c.line(450,105,545,300,(91,183,224),18)
    c.line(400,210,500,210,(213,237,248),14)
    c.line(355,300,545,300,(74,160,204),7)
    c.text("ARION",340,13,(235,247,255))
    c.text("RAQAMLI STUDIYA",500,5,(89,202,245))
    # Services panel.
    c.rect(58,590,842,1050,(12,29,52))
    c.rect(58,590,842,598,(41,175,226))
    c.text("BIZNING XIZMATLAR",630,6,(226,244,255))
    items=[
        "REKLAMA DIZAYNI",
        "SOTUV MATNLARI",
        "MAHSULOT TAVSIFI",
        "TARJIMA VA TAHRIR",
        "VIDEO SSENARIY",
        "AI BIZNES KONTENT",
        "RAQAMLI SHABLONLAR",
    ]
    y=700
    for item in items:
        c.circle(105,y+13,7,(58,196,244),3)
        c.text(item,y,4,(220,235,248),center=False)
        y+=47
    # Footer CTA.
    c.rect(58,1080,842,1170,(16,105,151))
    c.text("BUYURTMA: @ARIONSTUDIO2026BOT",1100,3,(255,255,255))
    return c.png()
