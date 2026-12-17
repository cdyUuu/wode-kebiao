# 蓝色校验码 OCR 模型工具

`app/src/main/assets/captcha_ocr.bin` 的制作工具。模型是面向学校统一身份认证 4 位蓝色校验码的轻量 CTC 网络，推理端为纯 Kotlin（`CaptchaNet.kt` / `CaptchaOcr.kt`），无任何第三方依赖，权重约 620KB。

## 模型规格

| 项 | 值 |
|---|---|
| 输入 | 40×96 灰度，白底合成后 `(255-gray)/255`（越大=笔画越深） |
| 网络 | 4×Conv(3×3,padding=1)+BN+ReLU，前三层接 MaxPool2，第四层后高度均值池化 → 96×12，逐时间步 Linear(96→12) |
| 解码 | CTC 贪心（blank=0），字符集 `2348adepkwx`（11 类 + blank = 12） |
| 权重文件 | 头 `KBOC1\0\0\0`（8B）+ int32 数量 + float32 LE 数组；BN 已折叠进卷积 |
| 权重顺序 | `c1W c1B c2W c2B c3W c3B c4W c4B fcW fcB`，共 158412 个 float |
| 验证集表现 | 整串准确率约 98.2%（训练集以真实样本为主） |

## 制作流程

```bash
pip install torch pillow ddddocr numpy

# 1) 收集学校 SSO 校验码图片（PNG/JPG）放到 data/raw/
# 2) ddddocr 自动打标 → data/labels.json
python3 label.py
#    ⚠️ 打开 labels.json 人工校对：空值和错字必须改正（ddddocr 字符集与本项目不同）

# 3)（可选）合成样本扩充训练集
python3 synth.py 300

# 4) 训练并导出到 app/src/main/assets/captcha_ocr.bin
python3 train.py --epochs 60 --batch 32

# 5) 仅从已有 checkpoint 重新导出
python3 train.py --export-only data/last.pt
```

## 关键约定（改动需与 Kotlin 端同步）

- **预处理**：白底 alpha 合成 → 缩放 96×40 → `(255-gray)/255`。对应 `CaptchaOcr.kt`。
- **卷积核布局**：Kotlin `conv()` 中 weight 按 `[cout][cin][3][3]` 存入，`train.py` 用 PyTorch `Conv2d` 默认布局一致，可直接展平。
- **BN 折叠**：`W'=W·γ/σ`，`b'=β-μ·γ/σ`，使 Kotlin 端无需 BN 层。
- **dtype/字节序**：float32 小端；头部 int32 小端记录 float 个数，`CaptchaNet.fromBytes()` 据此读取。

修改字符集或网络结构时，必须同时改 `train.py`、`CaptchaNet.kt`、`CaptchaOcr.kt` 的对应常量。
