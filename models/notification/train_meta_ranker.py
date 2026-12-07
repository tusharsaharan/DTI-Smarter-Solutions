"""Phase 4: Train a compact LightGBM Priority Meta-Ranker over derived notification features.

Never touches `teacher_cases.json`. Uses the calibrated encoder + intent head outputs combined
with synthetic sender-tier, personalization-lean, app-category, and rule-cue episodes from
`train` and `temperature` splits, exports `ranker_head.json` to Android assets, updates
`manifest.json`, and emits `ranker_golden.json` for Python-vs-Kotlin numerical parity.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import random

import lightgbm as lgb
import numpy as np

from train_intent_head import ASSETS, CLASSES, DIRECTORY, Encoder, predict, sha, softmax

FEATURE_NAMES = [
    "p_action", "p_safety", "p_time", "p_cancelled", "p_info", "p_promo",
    "semantic_confidence", "semantic_margin",
    "rule_is_safety", "rule_is_time", "rule_is_action", "rule_is_low_priority",
    "rule_abstain", "has_deadline_or_urgency", "is_email",
    "sender_tier_norm", "personal_lean_norm", "app_prior_norm",
]

PRIORITY_INTENTS = {"SAFETY_CRITICAL", "TIME_SENSITIVE"}


def serialize_lgbm_tree(tree_dict: dict) -> dict:
    """Flatten a LightGBM tree dictionary into compact parallel arrays for Kotlin."""
    nodes: list[dict] = []

    def walk(node: dict) -> int:
        idx = len(nodes)
        nodes.append({
            "splitFeature": 0,
            "threshold": 0.0,
            "defaultLeft": True,
            "leftChild": -1,
            "rightChild": -1,
            "leafValue": 0.0,
        })
        if "leaf_value" in node:
            nodes[idx]["leafValue"] = float(node["leaf_value"])
        else:
            nodes[idx]["splitFeature"] = int(node["split_feature"])
            nodes[idx]["threshold"] = float(node["threshold"])
            nodes[idx]["defaultLeft"] = bool(node.get("default_left", True))
            nodes[idx]["leftChild"] = walk(node["left_child"])
            nodes[idx]["rightChild"] = walk(node["right_child"])
        return idx

    walk(tree_dict["tree_structure"])
    return {
        "splitFeature": [n["splitFeature"] for n in nodes],
        "threshold": [n["threshold"] for n in nodes],
        "defaultLeft": [n["defaultLeft"] for n in nodes],
        "leftChild": [n["leftChild"] for n in nodes],
        "rightChild": [n["rightChild"] for n in nodes],
        "leafValue": [n["leafValue"] for n in nodes],
    }


def synthesize_episodes(cases: list[dict], vectors: np.ndarray, head: dict, seed: int = 1729):
    rng = random.Random(seed)
    predicted, probs, margins, _ = predict(vectors, head)
    x_rows = []
    y_rows = []
    for case, pred, prob_vec, margin in zip(cases, predicted, probs, margins):
        label = case["expected"]
        abstain = pred == "UNCERTAIN"
        # Generate 4 contextual episodes per message across sender tier, history lean, and app prior.
        for _ in range(4):
            tier_norm = rng.choice([0.0, 8.0 / 18.0, 12.0 / 18.0, 1.0])
            personal_lean = rng.choice([-0.8, -0.3, 0.0, 0.3, 0.8])
            is_email = 1.0 if ":" in case["text"] or "interview" in case["text"].lower() else 0.0
            app_prior = 0.0 if is_email else rng.choice([0.0, -0.8, -1.0])

            rule_safety = 1.0 if (not abstain and pred == "SAFETY_CRITICAL") else 0.0
            rule_time = 1.0 if (not abstain and pred == "TIME_SENSITIVE") else 0.0
            rule_action = 1.0 if (not abstain and pred == "ACTION_REQUIRED") else 0.0
            rule_low = 1.0 if (not abstain and pred in ("PROMOTION", "CANCELLED_OR_RESOLVED")) else 0.0
            has_deadline = 1.0 if label in ("SAFETY_CRITICAL", "TIME_SENSITIVE") else 0.0

            row = [
                float(prob_vec[0]), float(prob_vec[1]), float(prob_vec[2]),
                float(prob_vec[3]), float(prob_vec[4]), float(prob_vec[5]),
                0.0 if abstain else float(prob_vec.max()),
                float(margin),
                rule_safety, rule_time, rule_action, rule_low,
                1.0 if abstain else 0.0,
                has_deadline,
                is_email,
                tier_norm,
                personal_lean,
                app_prior,
            ]
            # Ground truth priority target: urgent/time-sensitive, or action from engaged/close contact.
            is_priority = (
                label in PRIORITY_INTENTS
                or (label == "ACTION_REQUIRED" and (tier_norm >= 0.65 or personal_lean >= 0.3))
            )
            x_rows.append(row)
            y_rows.append(1 if is_priority else 0)
    return np.asarray(x_rows, dtype=np.float32), np.asarray(y_rows, dtype=np.int32)


def main() -> None:
    manifest_path = ASSETS / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    head = json.loads((ASSETS / "intent_head.json").read_text(encoding="utf-8"))
    dataset = json.loads((DIRECTORY / "synthetic_intent_cases.json").read_text(encoding="utf-8"))
    train_cases = [c for c in dataset["cases"] if c["split"] in ("train", "temperature")]

    encoder = Encoder(manifest)
    vectors, _, _ = encoder.encode(train_cases)
    x_train, y_train = synthesize_episodes(train_cases, vectors, head)

    clf = lgb.LGBMClassifier(
        n_estimators=16,
        max_depth=3,
        num_leaves=6,
        learning_rate=0.14,
        min_child_samples=12,
        subsample=0.9,
        colsample_bytree=0.9,
        random_state=1729,
        verbose=-1,
    )
    clf.fit(x_train, y_train)
    booster_dump = clf.booster_.dump_model()
    trees = [serialize_lgbm_tree(t) for t in booster_dump["tree_info"]]

    probs = clf.predict_proba(x_train)[:, 1]
    acc = float(((probs >= 0.5) == y_train).mean())
    print(f"Trained LightGBM meta-ranker on {len(x_train)} episodes (train acc={acc:.4f}, trees={len(trees)})")

    ranker_payload = {
        "version": 1,
        "algorithm": "LightGBM GBDT (16 trees, max_depth=3) over derived semantic/rule/personalization features",
        "featureNames": FEATURE_NAMES,
        "baseScore": 0.0,
        "trees": trees,
    }
    ranker_path = ASSETS / "ranker_head.json"
    ranker_path.write_text(json.dumps(ranker_payload, separators=(",", ":"), allow_nan=False) + "\n", encoding="utf-8")

    manifest["files"][ranker_path.name] = {"sha256": sha(ranker_path), "bytes": ranker_path.stat().st_size}
    manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")

    # Emit 6 deterministic golden feature vectors for Kotlin-vs-LightGBM exact parity verification.
    golden_indices = [0, 15, 64, 140, 260, 420]
    golden_cases = [
        {
            "id": f"ranker_golden_{i}",
            "features": [float(v) for v in x_train[i]],
            "expectedProbability": float(probs[i]),
            "expectedScore": int(round(float(probs[i]) * 100.0)),
        }
        for i in golden_indices
    ]
    (DIRECTORY / "ranker_golden.json").write_text(
        json.dumps({"ranker_sha256": sha(ranker_path), "cases": golden_cases}, separators=(",", ":")) + "\n",
        encoding="utf-8",
    )
    print(f"Exported ranker_head.json ({ranker_path.stat().st_size} bytes) + ranker_golden.json")


if __name__ == "__main__":
    main()
