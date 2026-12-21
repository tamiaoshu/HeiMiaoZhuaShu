#!/bin/bash
# 只在构建机下载。应用将模型打入安装包，手机首次听写无需联网下载。
set -euo pipefail
cd "$(dirname "$0")/.."
cache=.speech
mkdir -p "$cache/assets/asr"
fetch_verified() {
    local dest="$cache/$1" expected="$2" url="$3" tmp
    if [[ -f "$dest" && "$(shasum -a 256 "$dest" | cut -d ' ' -f1)" == "$expected" ]]; then return; fi
    tmp=$(mktemp "$dest.XXXXXX")
    if ! curl --proto '=https' --proto-redir '=https' --retry 3 -fsSL --connect-timeout 25 --max-time 900 "$url" -o "$tmp" ||
        [[ "$(shasum -a 256 "$tmp" | cut -d ' ' -f1)" != "$expected" ]]; then
        rm -f "$tmp"
        echo "无法下载或校验 $1" >&2
        exit 1
    fi
    mv "$tmp" "$dest"
}
mixed=https://huggingface.co/csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en/resolve/8e40c43232a1c5c66c82111efc5820d3accca11b
fetch_verified sherpa-onnx-1.12.23.aar 67aa920e08c6fb6d784009ae8c58f8a151c59041bdf77fd90bbbe56eb9522975 \
    https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.23/sherpa-onnx-1.12.23.aar
base=https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07
fetch_verified assets/asr/model.int8.onnx c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51 "$base/model.int8.onnx"
fetch_verified assets/asr/tokens.txt f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc "$base/tokens.txt"
fetch_verified assets/asr/silero_vad.onnx 9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6 \
    https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx
if [[ "${1:-}" == "--test" ]]; then
    mkdir -p "$cache/test"
    fetch_verified test/zh.wav b77f1794fe374a0ba1ee1dc458bfaf9349496cbbfc32780c50ba3c5a7ad8e373 \
        "$base/test_wavs/zh.wav"
    fetch_verified test/speech.wav 7d93384ca14702cc584a7a33fe2fed92e89e708549161cb12ea38c916882103b "$mixed/test_wavs/0.wav"
fi
