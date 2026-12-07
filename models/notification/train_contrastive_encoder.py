"""Phase 3: Contrastive fine-tuning (SetFit-style) and INT8 ONNX export for the multilingual encoder.

Trains strictly on the disjoint `train` split of `synthetic_intent_cases.json` using
CosineSimilarityLoss over positive/negative pairs, exports the full pooling + Dense(512) + L2
pipeline to ONNX, quantizes weights to QInt8, and updates `manifest.json` checksums.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import random

os.environ["TOKENIZERS_PARALLELISM"] = "false"

import numpy as np
import onnx
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic
import torch
import torch.nn as nn
import torch.nn.functional as F
from huggingface_hub import snapshot_download
from sentence_transformers import SentenceTransformer

REPO = "sentence-transformers/distiluse-base-multilingual-cased-v2"
REVISION = "bfe45d0732ca50787611c0fe107ba278c7f3f889"
DIRECTORY = Path(__file__).resolve().parent
ROOT = DIRECTORY.parents[1]
ASSETS = ROOT / "apps/mobile/modules/attune-native/android/src/main/assets/notification_semantics"
CACHE = DIRECTORY / ".cache"
SEED = 1729


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def build_contrastive_pairs(train_cases: list[dict], seed: int = SEED) -> list[tuple[str, str, float]]:
    rng = random.Random(seed)
    by_label: dict[str, list[str]] = {}
    ood_texts: list[str] = []
    for case in train_cases:
        if case["expected"] == "UNCERTAIN":
            ood_texts.append(case["text"])
        else:
            by_label.setdefault(case["expected"], []).append(case["text"])
    labels = sorted(by_label.keys())
    all_id_texts = [t for texts in by_label.values() for t in texts]
    examples: list[tuple[str, str, float]] = []
    # Balanced positive + hard negative pairs per training message.
    for label, texts in by_label.items():
        other_labels = [l for l in labels if l != label]
        for text in texts:
            pos_candidates = [t for t in texts if t != text]
            for pos in rng.sample(pos_candidates, k=min(3, len(pos_candidates))):
                examples.append((text, pos, 1.0))
            for _ in range(3):
                neg_label = rng.choice(other_labels)
                neg = rng.choice(by_label[neg_label])
                examples.append((text, neg, 0.0))
    # Pull OOD/fragment/prompt-injection training inputs orthogonal to all 6 classes.
    for ood in ood_texts:
        for id_text in rng.sample(all_id_texts, k=min(6, len(all_id_texts))):
            examples.append((ood, id_text, 0.0))
    rng.shuffle(examples)
    return examples


class ExportableEncoder(nn.Module):
    def __init__(self, st_model: SentenceTransformer):
        super().__init__()
        self.transformer = st_model[0].auto_model
        self.dense = st_model[2].linear
        self.activation = st_model[2].activation_function

    def forward(self, input_ids: torch.Tensor, attention_mask: torch.Tensor) -> torch.Tensor:
        token_embeddings = self.transformer(input_ids=input_ids, attention_mask=attention_mask)[0]
        mask_expanded = attention_mask.unsqueeze(-1).to(token_embeddings.dtype)
        summed = torch.sum(token_embeddings * mask_expanded, dim=1)
        counts = torch.clamp(mask_expanded.sum(dim=1), min=1e-9)
        pooled = summed / counts
        projected = self.activation(self.dense(pooled))
        return F.normalize(projected, p=2, dim=1)


def main() -> None:
    random.seed(SEED)
    np.random.seed(SEED)
    torch.manual_seed(SEED)

    CACHE.mkdir(parents=True, exist_ok=True)
    local_dir = snapshot_download(
        REPO,
        revision=REVISION,
        cache_dir=CACHE,
        allow_patterns=[
            "*.json",
            "*.txt",
            "model.safetensors",
            "pytorch_model.bin",
            "1_Pooling/*",
            "2_Dense/*",
        ],
    )
    dataset = json.loads((DIRECTORY / "synthetic_intent_cases.json").read_text(encoding="utf-8"))
    train_cases = [c for c in dataset["cases"] if c["split"] == "train"]
    print(f"Loaded {len(train_cases)} disjoint train cases from synthetic_intent_cases.json")

    device = "mps" if torch.backends.mps.is_available() else "cpu"
    model = SentenceTransformer(local_dir, device=device)
    model.max_seq_length = 128

    pairs = build_contrastive_pairs(train_cases)
    print(f"Training contrastive encoder on {len(pairs)} pairs (device={device})...", flush=True)
    wrapper = ExportableEncoder(model).to(device)
    wrapper.train()
    tokenizer = model.tokenizer
    optimizer = torch.optim.AdamW(wrapper.parameters(), lr=2e-5, weight_decay=0.01)
    batch_size = 32
    for epoch in range(2):
        total_loss = 0.0
        steps = 0
        for start in range(0, len(pairs), batch_size):
            batch = pairs[start:start + batch_size]
            a_tok = tokenizer([p[0] for p in batch], padding=True, truncation=True, max_length=128, return_tensors="pt").to(device)
            b_tok = tokenizer([p[1] for p in batch], padding=True, truncation=True, max_length=128, return_tensors="pt").to(device)
            targets = torch.tensor([p[2] for p in batch], dtype=torch.float32, device=device)
            emb_a = wrapper(a_tok["input_ids"], a_tok["attention_mask"])
            emb_b = wrapper(b_tok["input_ids"], b_tok["attention_mask"])
            cos_sim = (emb_a * emb_b).sum(dim=1)
            loss = F.mse_loss(cos_sim, targets)
            optimizer.zero_grad()
            loss.backward()
            optimizer.step()
            total_loss += float(loss.item())
            steps += 1
        print(f"Epoch {epoch + 1}/2 avg_loss={total_loss / max(steps, 1):.4f}", flush=True)

    wrapper.to("cpu").eval()
    sample = tokenizer(
        ["Your technical interview is scheduled tomorrow at 4 pm.", "Flash sale ends tonight"],
        padding=True,
        truncation=True,
        max_length=128,
        return_tensors="pt",
    )
    with torch.no_grad():
        torch_out = wrapper(sample["input_ids"], sample["attention_mask"]).numpy()

    fp32_path = CACHE / "encoder_fp32.onnx"
    qint8_path = ASSETS / "encoder.onnx"
    torch.onnx.export(
        wrapper,
        (sample["input_ids"], sample["attention_mask"]),
        str(fp32_path),
        input_names=["input_ids", "attention_mask"],
        output_names=["sentence_embedding"],
        dynamic_axes={
            "input_ids": {0: "batch", 1: "seq"},
            "attention_mask": {0: "batch", 1: "seq"},
            "sentence_embedding": {0: "batch"},
        },
        opset_version=17,
        dynamo=False,
    )

    quantize_dynamic(
        model_input=str(fp32_path),
        model_output=str(qint8_path),
        weight_type=QuantType.QInt8,
    )

    onnx.checker.check_model(str(qint8_path))
    sess_opts = ort.SessionOptions()
    sess_opts.intra_op_num_threads = 2
    sess = ort.InferenceSession(str(qint8_path), sess_options=sess_opts, providers=["CPUExecutionProvider"])
    ort_out = sess.run(
        ["sentence_embedding"],
        {
            "input_ids": sample["input_ids"].numpy().astype(np.int64),
            "attention_mask": sample["attention_mask"].numpy().astype(np.int64),
        },
    )[0]
    max_delta = float(np.max(np.abs(torch_out - ort_out)))
    norms = np.linalg.norm(ort_out, axis=1)
    assert ort_out.shape == (2, 512), f"Unexpected shape: {ort_out.shape}"
    assert np.allclose(norms, 1.0, atol=1e-4), f"Unnormalized embeddings: {norms}"
    assert max_delta < 0.08, f"Quantization drift too high: {max_delta}"

    manifest_path = ASSETS / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    manifest["files"]["encoder.onnx"] = {"sha256": sha(qint8_path), "bytes": qint8_path.stat().st_size}
    manifest["note"] = (
        "Contrastively fine-tuned multilingual encoder (QInt8 ONNX) with six-class local linear head. "
        "Temperature/confidence/margin/OOD gates calibrated on disjoint synthetic families."
    )
    manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Exported INT8 encoder.onnx ({qint8_path.stat().st_size} bytes, max_delta={max_delta:.5f})")


if __name__ == "__main__":
    main()
