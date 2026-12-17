#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
用 ddddocr 自动给 data/raw/ 下的校验码图片打标，生成 labels.json。

由于 ddddocr 训练字符集与本项目的 11 字符（2348adepkwx）不完全一致，
自动打标结果【必须人工校对】——逐条核对 labels.json，改错后再训练。

用法：
    python3 label.py
"""
import json
import os
import sys

import ddddocr

from train import CHARS, ROOT

RAW = os.path.join(ROOT, "data", "raw")
OUT = os.path.join(ROOT, "data", "labels.json")


def main():
    if not os.path.isdir(RAW):
        print(f"目录不存在：{RAW}", file=sys.stderr)
        return
    ocr = ddddocr.DdddOcr(show_ad=False)
    labels = {}
    files = [f for f in os.listdir(RAW)
             if f.lower().endswith((".png", ".jpg", ".jpeg", ".bmp"))]
    for name in sorted(files):
        with open(os.path.join(RAW, name), "rb") as f:
            raw = f.read()
        try:
            text = ocr.classification(raw).strip().lower()
        except Exception:
            text = ""
        # 只保留长度=4 且全部落在目标字符集的识别结果，其余留空待人工填
        if len(text) == 4 and all(c in CHARS for c in text):
            labels[name] = text
        else:
            labels[name] = ""
            print(f"[待人工] {name}: ddddocr -> {text!r}")
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(labels, f, ensure_ascii=False, indent=2)
    print(f"已写入 {OUT}（{len(labels)} 条，请人工校对空值与错误项）")


if __name__ == "__main__":
    main()
