#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
合成蓝色校验码样本，用于扩充训练集（真实样本仍以 data/raw 人工校对为准）。

模拟学校 SSO 的蓝色 4 位校验码：白/透明底、蓝色字符、轻微旋转与噪点。
文件名即标签，train.py 会自动读取 data/synth 下文件名作为标签。

用法：
    python3 synth.py 300        # 生成 300 张到 data/synth/
"""
import os
import random
import sys

from PIL import Image, ImageDraw, ImageFilter

from train import CHARS, ROOT, H, W

OUT = os.path.join(ROOT, "data", "synth")
BLUES = [(30, 60, 180), (20, 80, 200), (40, 40, 160), (0, 90, 190), (25, 50, 150)]


def font(size):
    # 依次尝试常见中英文字体，找不到就用默认
    cands = [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
        "/usr/share/fonts/truetype/liberation2/LiberationSans-Bold.ttf",
    ]
    from PIL import ImageFont
    for p in cands:
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()


def make(text, idx):
    im = Image.new("RGBA", (W, H), (255, 255, 255, 0))
    d = ImageDraw.Draw(im)
    # 干扰线
    col = random.choice(BLUES)
    for _ in range(random.randint(0, 2)):
        d.line([(random.randrange(W), random.randrange(H)),
                (random.randrange(W), random.randrange(H))],
               fill=col + (random.randint(30, 80),), width=1)
    # 字符（字宽自适应，居中分布）
    f = font(random.randint(H - 14, H - 6))
    step = W // (len(text) + 1)
    for i, ch in enumerate(text):
        c = random.choice(BLUES)
        ch_im = Image.new("RGBA", (step, H), (0, 0, 0, 0))
        ImageDraw.Draw(ch_im).text((2, -3), ch, font=f, fill=c + (255,))
        ang = random.randint(-14, 14)
        ch_im = ch_im.rotate(ang, expand=True, resample=Image.BICUBIC)
        im.alpha_composite(ch_im, (step * (i + 1) - step // 2, random.randint(-3, 3)))
    im = im.filter(ImageFilter.GaussianBlur(random.choice([0, 0, 0.4, 0.8])))
    im.save(os.path.join(OUT, f"{idx:05d}_{text}.png"))


def main():
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 300
    os.makedirs(OUT, exist_ok=True)
    for i in range(n):
        text = "".join(random.choice(CHARS) for _ in range(4))
        make(text, i)
    print(f"已生成 {n} 张到 {OUT}")


if __name__ == "__main__":
    main()
