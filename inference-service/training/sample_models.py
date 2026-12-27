"""Trains three small stand-in models on drawings, so Aegle can be tried without any dataset.

The real weights are not in the repository and need gigabytes of medical images to train. Without
them no model runs and the worklist stays empty, so there is nothing to look at. This draws simple
pictures (an outline of a chest, a cell, a head), trains the same ResNet-18 on them for a minute or
two, and saves the weights where the real ones would go.

THE RESULTS MEAN NOTHING MEDICALLY. The models have only seen drawings. Their version says
"sample", every drawing carries the words SAMPLE DRAWING, and existing weights are never replaced.

    cd inference-service && .venv/bin/python -m training.sample_models
"""
from __future__ import annotations

import json
import random
import sys

import numpy as np
import torch
from PIL import Image, ImageDraw, ImageFilter
from torch.nn import functional as F

from app.models import blood_smear_malaria, brain_mri_tumor, chest_xray_pneumonia
from app.models.resnet import IMAGENET_MEAN, IMAGENET_STD, build_resnet18
from app.registry import ADAPTERS, default_model_dir

VERSION = "0.0.0-sample"
SIDE = 256       # drawings are made at this size
INPUT_SIZE = 96  # and shrunk to this for the network, which keeps CPU training short
PER_LABEL = 120
EPOCHS = 5


def _blob(img: Image.Image, x: float, y: float, r: float, shade, blur: float) -> None:
    """A soft-edged ellipse, blended in place."""
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).ellipse((x - r, y - r * 0.8, x + r, y + r * 0.8), fill=230)
    img.paste(shade, mask=mask.filter(ImageFilter.GaussianBlur(blur)))


def _finish(img: Image.Image, rng: random.Random) -> Image.Image:
    # Grain and the caption are on every drawing whatever its label, so neither gives the answer away.
    noise = np.random.default_rng(rng.randrange(2**32)).normal(0, 6, (SIDE, SIDE, 1))
    img = Image.fromarray(np.clip(np.asarray(img, dtype=np.float32) + noise, 0, 255).astype(np.uint8))
    ImageDraw.Draw(img).text((8, SIDE - 16), "SAMPLE DRAWING", fill=(170, 170, 170))
    return img


def draw_chest(label: str, rng: random.Random) -> Image.Image:
    img = Image.new("RGB", (SIDE, SIDE), (28, 28, 28))
    dx, dy = rng.uniform(-8, 8), rng.uniform(-8, 8)
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((30 + dx, 24 + dy, 226 + dx, 250 + dy), 50, fill=(120, 120, 120))
    lungs = [(48 + dx, 48 + dy, 114 + dx, 206 + dy), (142 + dx, 48 + dy, 208 + dx, 206 + dy)]
    for box in lungs:
        d.ellipse(box, fill=(38, 38, 38))
        for i in range(6):
            y = box[1] + 18 + i * 23
            d.arc((box[0] - 8, y, box[2] + 8, y + 34), 200, 340, fill=(84, 84, 84), width=3)
    d.rectangle((122 + dx, 30 + dy, 134 + dx, 240 + dy), fill=(165, 165, 165))
    d.ellipse((112 + dx, 130 + dy, 176 + dx, 206 + dy), fill=(150, 150, 150))
    img = img.filter(ImageFilter.GaussianBlur(2))
    if label == "PNEUMONIA":
        box = rng.choice(lungs)
        _blob(img, (box[0] + box[2]) / 2 + rng.uniform(-10, 10), box[1] + rng.uniform(60, 125),
              rng.uniform(20, 32), (205, 205, 205), 7)
    return _finish(img, rng)


def draw_cell(label: str, rng: random.Random) -> Image.Image:
    img = Image.new("RGB", (SIDE, SIDE), (242, 234, 230))
    x, y, r = 128 + rng.uniform(-8, 8), 124 + rng.uniform(-8, 8), rng.uniform(88, 104)
    _blob(img, x, y, r, (222, 158, 160), 3)
    _blob(img, x, y, r * 0.4, (232, 182, 182), 12)
    if label == "PARASITIZED":
        for _ in range(rng.randint(1, 2)):
            a, q = x + rng.uniform(-42, 42), y + rng.uniform(-34, 34)
            d = ImageDraw.Draw(img)
            d.ellipse((a - 15, q - 15, a + 15, q + 15), outline=(96, 52, 140), width=5)
            d.ellipse((a + 8, q - 16, a + 20, q - 4), fill=(120, 30, 110))
    return _finish(img, rng)


def draw_head(label: str, rng: random.Random) -> Image.Image:
    img = Image.new("RGB", (SIDE, SIDE), (8, 8, 8))
    dx, dy = rng.uniform(-7, 7), rng.uniform(-7, 7)
    d = ImageDraw.Draw(img)
    d.ellipse((42 + dx, 22 + dy, 214 + dx, 234 + dy), fill=(170, 170, 170))
    d.ellipse((52 + dx, 32 + dy, 204 + dx, 224 + dy), fill=(88, 88, 88))
    d.line((128 + dx, 36 + dy, 128 + dx, 220 + dy), fill=(56, 56, 56), width=3)
    for side in (-1, 1):
        cx = 128 + dx + side * 20
        d.ellipse((cx - 9, 98 + dy, cx + 9, 146 + dy), fill=(36, 36, 36))
    img = img.filter(ImageFilter.GaussianBlur(2))
    side = rng.choice((-1, 1))
    if label == "MENINGIOMA":     # drawn bright and against the skull
        _blob(img, 128 + dx + side * 62, 90 + dy + rng.uniform(-8, 26), rng.uniform(15, 21), (225, 225, 225), 2)
    elif label == "GLIOMA":       # drawn large, dim-edged and inside the brain
        _blob(img, 128 + dx + side * 40, 150 + dy + rng.uniform(-14, 14), rng.uniform(25, 33), (172, 172, 172), 9)
    else:                         # PITUITARY: drawn small and central
        _blob(img, 128 + dx, 186 + dy + rng.uniform(-5, 5), rng.uniform(9, 13), (235, 235, 235), 2)
    return _finish(img, rng)


# model id -> (labels, how to draw one). Between them they reach every urgency the worklist shows.
SAMPLES = {
    chest_xray_pneumonia.MODEL_ID: (["NORMAL", "PNEUMONIA"], draw_chest),
    blood_smear_malaria.MODEL_ID: (["PARASITIZED", "UNINFECTED"], draw_cell),
    brain_mri_tumor.MODEL_ID: (["GLIOMA", "MENINGIOMA", "PITUITARY"], draw_head),
}


def _tensor(images: list[Image.Image], grayscale: bool) -> torch.Tensor:
    # The same steps as ResNetClassifier._preprocess, so training sees what serving will.
    rows = []
    for img in images:
        img = img.convert("L").convert("RGB") if grayscale else img
        rows.append(np.asarray(img.resize((INPUT_SIZE, INPUT_SIZE), Image.BILINEAR), dtype=np.float32) / 255)
    x = torch.from_numpy(np.stack(rows)).permute(0, 3, 1, 2)
    return (x - torch.tensor(IMAGENET_MEAN).view(1, 3, 1, 1)) / torch.tensor(IMAGENET_STD).view(1, 3, 1, 1)


def train(model_id: str) -> None:
    labels, draw = SAMPLES[model_id]
    adapter, out = ADAPTERS[model_id], default_model_dir()
    if (out / adapter.WEIGHTS_FILE).exists():
        print(f"{model_id}: weights already in {out}, left alone")
        return

    rng = random.Random(1)
    torch.manual_seed(1)
    # The last fifth of each label is kept back, only to notice if training went wrong.
    truth = [i for i in range(len(labels)) for _ in range(PER_LABEL)]
    x = _tensor([draw(labels[i], rng) for i in truth], adapter.GRAYSCALE)
    y = torch.tensor(truth)
    held = torch.arange(len(truth)) % PER_LABEL >= PER_LABEL * 4 // 5
    x_train, y_train = x[~held], y[~held]

    net = build_resnet18(len(labels), pretrained=False)
    optimiser = torch.optim.AdamW(net.parameters(), lr=1e-3)
    for _ in range(EPOCHS):
        net.train()
        for batch in torch.randperm(len(y_train)).split(24):
            optimiser.zero_grad()
            # Smoothing keeps the scores off 100%: certainty would be absurd from a model of drawings.
            F.cross_entropy(net(x_train[batch]), y_train[batch], label_smoothing=0.1).backward()
            optimiser.step()
    net.eval()
    with torch.no_grad():
        right = (net(x[held]).argmax(1) == y[held]).float().mean().item()
    if right < 0.9:
        sys.exit(f"{model_id}: only {right:.0%} of held-back drawings right, so nothing was saved")

    out.mkdir(parents=True, exist_ok=True)
    torch.save(net.state_dict(), out / adapter.WEIGHTS_FILE)
    # No test metrics are recorded: the registry would show them beside the real models' results.
    (out / adapter.META_FILE).write_text(json.dumps({
        "version": VERSION, "labels": labels, "input_size": INPUT_SIZE,
        "mean": IMAGENET_MEAN, "std": IMAGENET_STD,
        "metrics": {
            "dataset": "Computer drawings made by training/sample_models.py. No medical images.",
            "caveat": "SAMPLE MODEL. It has only seen drawings and its findings mean nothing medically.",
        },
    }, indent=2))
    print(f"{model_id}: saved to {out} ({right:.0%} of held-back drawings right)", flush=True)


if __name__ == "__main__":
    for name in SAMPLES:
        train(name)
