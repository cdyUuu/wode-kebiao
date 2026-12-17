#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
蓝色校验码离线 OCR 模型训练 / 导出工具。

产出与 app/src/main/assets/captcha_ocr.bin 完全兼容的权重文件，
供 CaptchaNet.kt（纯 Kotlin 推理）直接加载。

网络结构（与 CaptchaNet.kt 严格一致）：
    输入 1x40x96 灰度反向图（(255-gray)/255）
    Conv(1->32,k3,p1) + BN + ReLU + MaxPool2  -> 20x48
    Conv(32->64,k3,p1) + BN + ReLU + MaxPool2 -> 10x24
    Conv(64->96,k3,p1) + BN + ReLU + MaxPool2 -> 5x12
    Conv(96->96,k3,p1) + BN + ReLU             -> 5x12
    高度均值池化 -> 96x12 ; Linear(96->12) 逐时间步
    CTC 贪心解码（blank=0，字符集 2348adepkwx）

权重导出顺序（float32, little-endian）：
    c1W c1B c2W c2B c3W c3B c4W c4B fcW fcB
    BN 已折叠进卷积的 W/b；文件头 = b"KBOC1\\0\\0\\0" + int32(count)

依赖：pip install torch pillow ddddocr numpy
用法：
    python3 train.py                      # 用 data/ 下样本训练并导出
    python3 train.py --export-only chk.pt # 仅从已有 checkpoint 导出
"""
import argparse
import json
import os
import random
import struct
import sys

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from PIL import Image

CHARS = "2348adepkwx"          # 与 CaptchaNet.kt 一致
NCLASS = len(CHARS) + 1        # +1 = CTC blank(0)
H, W, T = 40, 96, 12
MAGIC = b"KBOC1\0\0\0"
ROOT = os.path.dirname(os.path.abspath(__file__))
DEFAULT_OUT = os.path.join(ROOT, "..", "..", "app", "src", "main", "assets", "captcha_ocr.bin")


class CaptchaCNN(nn.Module):
    def __init__(self):
        super().__init__()
        self.c1 = nn.Conv2d(1, 32, 3, padding=1, bias=False)
        self.b1 = nn.BatchNorm2d(32)
        self.c2 = nn.Conv2d(32, 64, 3, padding=1, bias=False)
        self.b2 = nn.BatchNorm2d(64)
        self.c3 = nn.Conv2d(64, 96, 3, padding=1, bias=False)
        self.b3 = nn.BatchNorm2d(96)
        self.c4 = nn.Conv2d(96, 96, 3, padding=1, bias=False)
        self.b4 = nn.BatchNorm2d(96)
        self.fc = nn.Linear(96, NCLASS)

    def forward(self, x):                       # x: [B,1,40,96]
        x = F.max_pool2d(F.relu(self.b1(self.c1(x))), 2)   # 20x48
        x = F.max_pool2d(F.relu(self.b2(self.c2(x))), 2)   # 10x24
        x = F.max_pool2d(F.relu(self.b3(self.c3(x))), 2)   # 5x12
        x = F.relu(self.b4(self.c4(x)))                    # 5x12
        x = x.mean(dim=2)                                  # 高度均值 -> [B,96,12]
        x = x.permute(2, 0, 1)                             # [12,B,96]
        return F.log_softmax(self.fc(x), dim=2)            # [12,B,12]


def fold_conv_bn(conv, bn):
    """把 BatchNorm 折叠进卷积：W'=W*gamma/sd, b'=beta-mean*gamma/sd。"""
    scale = bn.weight.data / torch.sqrt(bn.running_var + bn.eps)
    w = conv.weight.data * scale.view(-1, 1, 1, 1)
    b = bn.bias.data - bn.running_mean * scale
    return w.reshape(-1).cpu().numpy(), b.cpu().numpy()


def export_weights(model, out_path):
    """折叠 BN 并按 CaptchaNet.kt 的顺序导出为 KBOC1 二进制。"""
    parts = []
    for c, b in ((model.c1, model.b1), (model.c2, model.b2),
                 (model.c3, model.b3), (model.c4, model.b4)):
        w, bias = fold_conv_bn(c, b)
        parts.append(w.astype("<f4"))
        parts.append(bias.astype("<f4"))
    parts.append(model.fc.weight.data.reshape(-1).cpu().numpy().astype("<f4"))
    parts.append(model.fc.bias.data.cpu().numpy().astype("<f4"))
    flat = np.concatenate(parts)
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(MAGIC)
        f.write(struct.pack("<i", flat.size))
        f.write(flat.tobytes())
    print(f"[export] {out_path}  count={flat.size}  size={12 + flat.size * 4} bytes")
    return flat


def preprocess(pil):
    """白底合成 -> 缩放 96x40 -> (255-gray)/255，与 CaptchaOcr.kt 一致。"""
    im = pil.convert("RGBA")
    bg = Image.new("RGBA", im.size, (255, 255, 255, 255))
    bg.alpha_composite(im)
    bg = bg.convert("RGB").resize((W, H), Image.BILINEAR)
    a = np.asarray(bg, dtype=np.float32)
    gray = 0.299 * a[:, :, 0] + 0.587 * a[:, :, 1] + 0.114 * a[:, :, 2]
    return (255.0 - gray) / 255.0


def load_samples(data_dir):
    """读取 data/raw 与 data/synth：标签来自同名 .txt 或 labels.json。"""
    samples = []
    labels_map = {}
    lj = os.path.join(data_dir, "labels.json")
    if os.path.exists(lj):
        with open(lj, encoding="utf-8") as f:
            labels_map = json.load(f)
    for sub in ("raw", "synth"):
        d = os.path.join(data_dir, sub)
        if not os.path.isdir(d):
            continue
        for name in os.listdir(d):
            if not name.lower().endswith((".png", ".jpg", ".jpeg", ".bmp")):
                continue
            path = os.path.join(d, name)
            label = labels_map.get(name) or labels_map.get(os.path.join(sub, name))
            if not label:
                tb = os.path.splitext(path)[0] + ".txt"
                if os.path.exists(tb):
                    label = open(tb, encoding="utf-8").read().strip()
            if not label and sub == "synth":
                # synth.py 生成的文件名形如 00000_abcd.png，取最后一段作标签
                label = os.path.splitext(name)[0].split("_")[-1].lower()
            if not label or any(ch not in CHARS for ch in label):
                continue
            try:
                samples.append((preprocess(Image.open(path)), label))
            except Exception as e:
                print(f"[skip] {path}: {e}", file=sys.stderr)
    return samples


def encode(text):
    return [CHARS.index(c) + 1 for c in text]


def train(args):
    samples = load_samples(args.data)
    print(f"[data] {len(samples)} 张样本")
    if len(samples) < 20:
        print("样本太少（<20），请先运行 label.py 标注或 synth.py 合成。", file=sys.stderr)
        return
    rnd = random.Random(args.seed)
    rnd.shuffle(samples)
    n_val = max(1, int(len(samples) * 0.1))
    val, train_set = samples[:n_val], samples[n_val:]

    model = CaptchaCNN()
    opt = torch.optim.Adam(model.parameters(), lr=args.lr)
    ctc = nn.CTCLoss(blank=0, zero_infinity=True)

    def batchify(items):
        xs = torch.tensor(np.stack([s[0] for s in items]), dtype=torch.float32).unsqueeze(1)
        targets = []
        tlen = []
        for _, lab in items:
            e = encode(lab)
            targets.extend(e)
            tlen.append(len(e))
        tg = torch.tensor(targets, dtype=torch.long)
        return xs, tg, tlen

    best = 1e9
    for epoch in range(1, args.epochs + 1):
        model.train()
        rnd.shuffle(train_set)
        total = 0.0
        for i in range(0, len(train_set), args.batch):
            chunk = train_set[i:i + args.batch]
            xs, tg, tlen = batchify(chunk)
            out = model(xs)                      # [T,B,C]
            il = torch.full((len(chunk),), T, dtype=torch.long)
            loss = ctc(out.log_softmax(2), tg, il, torch.tensor(tlen, dtype=torch.long))
            opt.zero_grad()
            loss.backward()
            opt.step()
            total += loss.item() * len(chunk)
        # 验证：整串准确率
        model.eval()
        ok = 0
        with torch.no_grad():
            for lab, txt in val:
                x = torch.tensor(lab, dtype=torch.float32).view(1, 1, H, W)
                pred = model(x)[:, 0, :].argmax(1).cpu().numpy().tolist()
                s, prev = "", -1
                for k in pred:
                    if k != prev and k != 0:
                        s += CHARS[k - 1]
                    prev = k
                ok += (s == txt)
        acc = ok / max(1, len(val))
        print(f"[epoch {epoch:3d}] loss={total / len(train_set):.4f} val_acc={acc:.3%}")
        if loss.item() < best:
            best = loss.item()
            torch.save(model.state_dict(), os.path.join(args.data, "last.pt"))

    export_weights(model, args.out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default=os.path.join(ROOT, "data"))
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--epochs", type=int, default=60)
    ap.add_argument("--batch", type=int, default=32)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--export-only", metavar="CHECKPOINT")
    a = ap.parse_args()
    torch.manual_seed(a.seed)
    np.random.seed(a.seed)
    if a.export_only:
        m = CaptchaCNN()
        m.load_state_dict(torch.load(a.export_only, map_location="cpu"))
        m.eval()
        export_weights(m, a.out)
    else:
        train(a)


if __name__ == "__main__":
    main()
