#!/usr/bin/env bash
# Lädt das KI-Modell (SegFormer-B0, ADE20K, ONNX) in die App-Assets.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p app/src/main/assets
curl -fL --retry 3 -o app/src/main/assets/segformer_ade_b0.onnx \
  https://huggingface.co/Xenova/segformer-b0-finetuned-ade-512-512/resolve/main/onnx/model.onnx
ls -l app/src/main/assets/segformer_ade_b0.onnx
