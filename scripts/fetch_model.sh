#!/usr/bin/env bash
# Lädt die KI-Modelle in die App-Assets:
#  - SegFormer-B0 (ADE20K) für Wand/Boden/Decke/Fenster/Tür/Möbel
#  - Depth Anything V2 Small (Apache-2.0) für Tiefe aus dem Einzelbild
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p app/src/main/assets
curl -fL --retry 3 -o app/src/main/assets/segformer_ade_b0.onnx \
  https://huggingface.co/Xenova/segformer-b0-finetuned-ade-512-512/resolve/main/onnx/model.onnx
base=https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx
for f in model_quantized.onnx model_int8.onnx model_fp16.onnx model.onnx; do
  if curl -fL --retry 2 -o app/src/main/assets/depth_anything_v2_small.onnx "$base/$f"; then
    echo "Tiefenmodell: $f"; break
  fi
done
ls -l app/src/main/assets/
