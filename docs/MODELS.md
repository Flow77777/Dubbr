# Model bundles and licenses

Source: [sherpa-onnx releases](https://github.com/k2-fsa/sherpa-onnx/releases).
This repository repackages the downloaded files into flat `.zip` bundles for
first-run download by the app (`ModelManifest.kt`).

| Bundle | Source (zip name) | Files | License |
|---|---|---|---|
| ASR | `asr-models` / `sherpa-onnx-whisper-base.tar.bz2` | `base-encoder.onnx`, `base-decoder.onnx`, `base-tokens.txt` | Apache-2.0 (sherpa-onnx models) |
| Diarization (segments) | `speaker-segmentation-models` / `sherpa-onnx-pyannote-segmentation-3-0.tar.bz2` | `model.onnx` | MIT (pyannote) — see upstream |
| Speaker embeddings | `speaker-recongition-models` / `3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx` | `model.onnx` | Apache-2.0 (3D-Speaker) |
| MT | `mt-models` / `sherpa-onnx-voxnexus-mt-0.6b-int4.tar.bz2` | `encoder.onnx`, `decoder.onnx`, `shared_weights.data`, `tokenizer.json`, `original-README.md` | **VoxNexus MT Community License 1.0 + Google Gemma Terms** — see below |
| TTS | `tts-models` / `sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2` | `duration_predictor.int8.onnx`, `text_encoder.int8.onnx`, `vector_estimator.int8.onnx`, `vocoder.int8.onnx`, `tts.json`, `unicode_indexer.bin`, `voice.bin` | Apache-2.0 |

## VoxNexus MT redistribution

The VoxNexus MT 0.6B weights are **not** licensed under sherpa-onnx's
Apache-2.0. They are governed by the
[VoxNexus MT Community License 1.0](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B/blob/main/LICENSE)
and Google's [Gemma Terms of Use](https://ai.google.dev/gemma/terms).

- Non-commercial personal, academic, and research use: allowed without
  registration.
- **Commercial use** by an organization with annual revenue up to USD 1,000,000:
  requires registration before first use; above that threshold, an Enterprise
  License is required.
- Commercial products and services must display **“Powered by VoxNexus”**.
- Redistribution must include copies of the VoxNexus license and Gemma Terms
  and retain the upstream `NOTICE`, with only the derivative-model notice added.
  The bundled `original-README.md` in the model zip satisfies this requirement;
  review it before using or redistributing the weights.

## App

Code (this repository): Apache-2.0 or MIT — match the sherpa-onnx license
in the versions built. Native AAR: built from sherpa-onnx `master`, Apache-2.0.
