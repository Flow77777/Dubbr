#!/usr/bin/env python3
"""Real end-to-end test of the Dubbr dubbing pipeline, outside the APK.

This is NOT a unit test of the Android code. It is a genuine end-to-end test of
the Dubbr pipeline against a real video, run against the exact same native
engine (sherpa-onnx, built from master — the same source the app CI uses) and
the exact same model bundles the app ships (the `dubbr-models` release), on a
real MP4 muxed with a video track.

Why this exists: the app only ever produced CI-green APKs before this test. The v0.2.1/0.2.2
releases fixed OOM bugs by reading the code; this harness proves — or
disproves — that the pipeline actually *dubs*: decode -> diarize -> ASR ->
embeddings/characters -> translate -> TTS -> mix -> mux.

Test input: the app ships no sample videos, so the harness *generates* a real
video: two Portuguese-speaking-style English speech clips synthesized with the
app's own Supertonic TTS weights (two distinct base voices, like two actors),
muxed with a real video track and real MP4 muxing via ffmpeg. This exercises the
full chain including language detection, diarization, ASR, translation, TTS,
mixed-voice character voices, the mix, and the mux — everything the app does,
with the same models and the same native engine.

Usage:
  python3 tools/real_pipeline_test.py [--workdir DIR] [--artifacts DIR]
                                     [--ffmpeg PATH] [--ffprobe PATH]
                                     [--keep-intermediates] [--skip-input-build --existing-video VIDEO]

Exit code 0 on PASS, 1 on FAIL. Prints a full report at the end.
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import wave
from pathlib import Path

import numpy as np

SAMPLE_RATE = 16000
SAMPLE_RATE_IN = 16000
TACHY = False  # keep serial
MODEL_REPO = "Flow77777/Dubbr"
MODEL_TAG = "dubbr-models"

MODELS = {
    # key -> (zip, unpacked dir name)
    "whisper": ("whisper-base.zip", "sherpa-onnx-whisper-base"),
    "pyannote": ("pyannote.zip", "sherpa-onnx-pyannote-segmentation-3-0"),
    "wespeaker": ("wespeaker.zip", "wespeaker"),
    "mt": ("voxnexus-mt-int4.zip", "sherpa-onnx-voxnexus-mt-0.6b-int4"),
    "supertonic": ("supertonic3.zip", "sherpa-onnx-supertonic-3-tts-int8-2026-05-11"),
}

# English clips synthesized with two different base voices — "actors".
ACTOR_TEXTS = [
    "Hello everyone, welcome to our show.",
    "Today we talk about how technology works.",
]

# ---------------------------------------------------------------------------
# Small utilities
# ---------------------------------------------------------------------------


def log(msg: str) -> None:
    print(f"[e2e] {msg}", flush=True)


def fail(msg: str) -> None:
    print(f"[e2e] FAIL: {msg}", file=sys.stderr, flush=True)
    sys.exit(1)


def run(cmd, check=True, capture=False, cwd=None):
    proc = subprocess.run(cmd, capture_output=capture, text=True, cwd=cwd)
    if check and proc.returncode != 0:
        tail = (proc.stdout + "\n" + proc.stderr).strip().splitlines()[-15:] if capture else []
        raise RuntimeError(
            f"command failed ({' '.join(cmd)}), exit {proc.returncode}:\n"
            + ("\n".join(tail) if tail else "")
        )
    return proc


def probe_duration_sec(ffprobe, path: Path) -> float:
    out = run(
        [ffprobe, "-v", "error", "-show_entries", "format=duration",
         "-of", "csv=p=0", str(path)],
        capture=True,
    ).stdout.strip()
    return float(out or "0")


def track_probe(ffprobe, path: Path):
    # Be tolerant: ffprobe output formats differ across versions. Return the
    # codec_type of every stream ("video" / "audio" / ...), one per line.
    proc = run(
        [ffprobe, "-v", "error", "-show_entries", "stream=codec_type",
         "-of", "csv=p=0", str(path)],
        capture=True, check=False,
    )
    tracks = []
    for line in proc.stdout.strip().splitlines():
        line = line.strip().strip('"')
        if not line:
            continue
        # Normalize whatever the format is into a plain codec_type token.
        if "," in line:
            line = line.split(",")[0].strip()
        tracks.append(line)
    return tracks


def rms(samples) -> float:
    s = np.asarray(samples, dtype=np.float64)
    if s.size == 0:
        return 0.0
    return float(np.sqrt(np.mean(s * s)))


def resample_floats(samples: np.ndarray, out_len: int) -> np.ndarray:
    """Mirror of AudioUtils.resampleFloats (linear interpolation)."""
    if out_len <= 0:
        return np.array([], dtype=np.float32)
    if samples.size == 0:
        return np.zeros(out_len, dtype=np.float32)
    if out_len == samples.size:
        return samples.astype(np.float32).copy()
    ratio = samples.size / out_len
    out = np.zeros(out_len, dtype=np.float32)
    for i in range(out_len):
        src = i * ratio
        i0 = int(src)
        frac = src - i0
        i1 = min(i0 + 1, samples.size - 1)
        i0 = min(i0, samples.size - 1)
        out[i] = samples[i0] + (samples[i1] - samples[i0]) * frac
    return out


# ---------------------------------------------------------------------------
# Models
# ---------------------------------------------------------------------------


def ensure_models(workdir: Path, ffmpeg: str, extract_only=False) -> Path:
    models_dir = workdir / "models"
    models_dir.mkdir(parents=True, exist_ok=True)
    missing = []
    for key, (zip_name, dir_name) in MODELS.items():
        target = models_dir / dir_name
        ready = target / ".ready"
        if ready.exists() and any(target.iterdir()):
            continue
        missing.append((key, zip_name, dir_name))

    if not missing:
        log(f"all bundles present at {models_dir}")
        return models_dir

    log(f"downloading {len(missing)} model bundle(s) from release {MODEL_TAG}...")
    for key, zip_name, dir_name in missing:
        zip_path = workdir / zip_name
        if not zip_path.exists():
            url = f"https://github.com/{MODEL_REPO}/releases/download/{MODEL_TAG}/{zip_name}"
            log(f"  {key}: {url}")
            try:
                run(["curl", "-fSL", "--retry", "3", "-o", str(zip_path), url])
            except RuntimeError as e:
                raise RuntimeError(
                    f"downloading model bundle {key} from release {MODEL_TAG} failed: {e} — "
                    "check that the release assets are still published and that the runner "
                    "network can reach github.com. Note the app downloads the same assets "
                    "with the same URL, so a failure here would mean the app cannot download "
                    "models either."
                ) from e
        target = models_dir / dir_name
        target.mkdir(parents=True, exist_ok=True)
        # Extract with the stdlib so we don't depend on the `unzip` binary.
        import zipfile
        with zipfile.ZipFile(str(zip_path)) as zf:
            zf.extractall(str(target))
        # If the zip nested directories deeper than expected, hoist every file
        # to the top of the target dir (the app expects top-level files for
        # whisper/mt/supertonic). This is a no-op for flat zips.
        nested = [p for p in target.iterdir() if p.is_dir()]
        if nested:
            files = [f for f in target.rglob("*") if f.is_file()]
            for f in files:
                dst = target / f.name
                if dst.exists():
                    raise RuntimeError(
                        f"name collision after flattening nested zip: {dst.name}"
                    )
                shutil.move(str(f), str(dst))
            # remove leftover nested directories
            for d in sorted([p for p in target.iterdir() if p.is_dir()],
                            key=lambda p: len(p.parts), reverse=True):
                shutil.rmtree(d, ignore_errors=True)
        (target / ".ready").write_text("ok")
        zip_path.unlink()
        log(f"  {key}: {len(list(target.iterdir()))} file(s)")

    # Verify the expected required files actually landed (fail fast with a
    # clear message instead of a confusing downstream crash).
    required = {
        "whisper": ["base-encoder.onnx", "base-decoder.onnx", "base-tokens.txt"],
        "mt": ["encoder.onnx", "decoder.onnx", "tokenizer.json"],
        "supertonic": [
            "voice.bin", "duration_predictor.int8.onnx", "text_encoder.int8.onnx",
            "vector_estimator.int8.onnx", "vocoder.int8.onnx", "tts.json",
            "unicode_indexer.bin",
        ],
    }
    for key, (zip_name, dir_name) in MODELS.items():
        target = models_dir / dir_name
        if key in required:
            for fname in required[key]:
                if not (target / fname).exists():
                    raise RuntimeError(f"missing required file {fname} in bundle {dir_name}")
        else:
            if not any(target.rglob("*.onnx")):
                raise RuntimeError(f"no .onnx model found in bundle {dir_name}")

    return models_dir


# ---------------------------------------------------------------------------
# Stage 0: build a real video (TTS speech + real video track)
# ---------------------------------------------------------------------------


def build_test_video(
    workdir: Path,
    models_dir: Path,
    ffmpeg: str,
    tts_engine,
    speak_voices: list[int],
    sentences: list[str],
) -> Path:
    """Render a two-speaker video the way a real dub would arrive: real MP4,
    two actors whose speech is synthesized by the app's own Supertonic engine."""
    clips = []
    for sid, text in zip(speak_voices, sentences):
        out = tts_engine.generate(text=text, sid=sid, speed=1.0)
        native_rate = out.sample_rate or SAMPLE_RATE
        clip = np.asarray(out.samples, dtype=np.float32).copy()
        if clip.size == 0:
            # Fall back to the default voice (sid 0) if this base voice produced nothing.
            if sid != 0:
                out = tts_engine.generate(text=text, sid=0, speed=1.0)
                native_rate = out.sample_rate or SAMPLE_RATE
                clip = np.asarray(out.samples, dtype=np.float32).copy()
            if clip.size == 0:
                raise RuntimeError(f"TTS produced no samples for voice {sid}: {text!r}")
        # Resample the native TTS rate to 16 kHz (mirrors the app's window-time-fit
        # path, but done correctly up front: plain length reshape of a non-16 kHz
        # signal produces a wrong-length video track).
        if native_rate != SAMPLE_RATE:
            target_len = int(round(clip.size * SAMPLE_RATE / native_rate))
            clip = resample_floats(clip, target_len)
        clips.append(clip)

    gap = np.zeros(int(0.6 * SAMPLE_RATE), dtype=np.float32)
    mix = np.concatenate([clips[0], gap, clips[1]]) if len(clips) == 2 else clips[0]
    log(f"test speech: {len(mix) / SAMPLE_RATE:.2f}s total (A={len(clips[0])/SAMPLE_RATE:.1f}s, "
        f"B={len(clips[1])/SAMPLE_RATE:.1f}s)")

    wav_path = workdir / "input_speech.wav"
    with wave.open(str(wav_path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SAMPLE_RATE)
        w.writeframes((np.clip(mix, -1.0, 1.0) * 32767).astype(np.int16).tobytes())

    duration = len(mix) / SAMPLE_RATE + 0.5
    video_path = workdir / "test_input.mp4"
    run([
        ffmpeg, "-y",
        "-f", "lavfi", "-i", f"testsrc=duration={duration:.2f}:size=640x360:rate=24",
        "-i", str(wav_path),
        "-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "ultrafast",
        "-c:a", "aac", "-b:a", "96k", "-shortest",
        str(video_path),
    ])
    log(f"test video built: {video_path} ({probe_duration_sec(ffprobe_global, video_path):.2f}s)")
    return video_path


ffprobe_global = None  # set at runtime (module-level to keep helpers simple)


def ffprobe_find():
    env_ff = os.environ.get("FFPROBE", "")
    if env_ff and Path(env_ff).exists():
        return env_ff
    for name in ("ffprobe", "ffprobe.exe"):
        found = shutil.which(name)
        if found:
            return found
    raise RuntimeError("ffprobe not found — install ffmpeg or set FFPROBE env var")


def ffmpeg_find():
    env_ff = os.environ.get("FFMPEG", "")
    if env_ff and Path(env_ff).exists():
        return env_ff
    for name in ("ffmpeg", "ffmpeg.exe"):
        found = shutil.which(name)
        if found:
            return found
    # Fallback: imageio-ffmpeg bundles a static ffmpeg binary.
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except ImportError:
        pass
    raise RuntimeError("ffmpeg not found — install ffmpeg or pip install imageio-ffmpeg")


# ---------------------------------------------------------------------------
# Native engines (mirror of the app's Engines.kt)
# ---------------------------------------------------------------------------


def build_tts(models_dir: Path, voice_bin: Path | None = None):
    import sherpa_onnx

    supertonic = models_dir / "sherpa-onnx-supertonic-3-tts-int8-2026-05-11"
    voice = str(voice_bin) if voice_bin else str(supertonic / "voice.bin")
    config = sherpa_onnx.OfflineTtsConfig(
        model=sherpa_onnx.OfflineTtsModelConfig(
            supertonic=sherpa_onnx.OfflineTtsSupertonicModelConfig(
                duration_predictor=str(supertonic / "duration_predictor.int8.onnx"),
                text_encoder=str(supertonic / "text_encoder.int8.onnx"),
                vector_estimator=str(supertonic / "vector_estimator.int8.onnx"),
                vocoder=str(supertonic / "vocoder.int8.onnx"),
                tts_json=str(supertonic / "tts.json"),
                unicode_indexer=str(supertonic / "unicode_indexer.bin"),
                voice_style=voice,
            ),
            debug=False,
            num_threads=2,
            provider="cpu",
        ),
    )
    if not config.validate():
        raise RuntimeError(f"invalid TTS config for {supertonic}")
    return sherpa_onnx.OfflineTts(config)


def build_asr(models_dir: Path):
    import sherpa_onnx

    whisper = models_dir / "sherpa-onnx-whisper-base"
    # The Python-level facade takes no positional-config constructor; the
    # supported entry point is the from_whisper factory. The C++ whisper path
    # converts decoded token ids to text via a SymbolTable built from `tokens` —
    # an empty `tokens` path yields an empty table and silent empty text for
    # every decode. The whisper bundle ships base-tokens.txt (upstream sherpa-onnx).
    return sherpa_onnx.OfflineRecognizer.from_whisper(
        encoder=str(whisper / "base-encoder.onnx"),
        decoder=str(whisper / "base-decoder.onnx"),
        tokens=str(whisper / "base-tokens.txt"),
        language="",  # auto-detect the source language
        task="transcribe",
        num_threads=4,
        decoding_method="greedy_search",
        provider="cpu",
    )


def build_diarizer(models_dir: Path):
    import sherpa_onnx

    pyannote_dir = models_dir / "sherpa-onnx-pyannote-segmentation-3-0"
    wespeaker_dir = models_dir / "wespeaker"
    pyannote_onnx = next(p for p in pyannote_dir.rglob("*.onnx"))
    wespeaker_onnx = next(p for p in wespeaker_dir.rglob("*.onnx"))
    config = sherpa_onnx.OfflineSpeakerDiarizationConfig(
        segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
            pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(
                model=str(pyannote_onnx),
            ),
        ),
        embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(
            model=str(wespeaker_onnx),
            num_threads=4,
            provider="cpu",
        ),
        clustering=sherpa_onnx.FastClusteringConfig(
            num_clusters=-1, threshold=0.5, compute_confidence=True,
        ),
        min_duration_on=0.2,
        min_duration_off=0.5,
    )
    return sherpa_onnx.OfflineSpeakerDiarization(config)


def build_speaker_extractor(models_dir: Path):
    import sherpa_onnx

    wespeaker_dir = models_dir / "wespeaker"
    wespeaker_onnx = next(p for p in wespeaker_dir.rglob("*.onnx"))
    return sherpa_onnx.SpeakerEmbeddingExtractor(
        sherpa_onnx.SpeakerEmbeddingExtractorConfig(
            model=str(wespeaker_onnx), num_threads=4, provider="cpu",
        )
    )


def build_translator(models_dir: Path):
    import sherpa_onnx

    mt = models_dir / "sherpa-onnx-voxnexus-mt-0.6b-int4"
    config = sherpa_onnx.OfflineMachineTranslationConfig(
        model=sherpa_onnx.OfflineMachineTranslationModelConfig(
            voxnexus=sherpa_onnx.OfflineMachineTranslationVoxNexusModelConfig(
                encoder=str(mt / "encoder.onnx"),
                decoder=str(mt / "decoder.onnx"),
                tokenizer=str(mt / "tokenizer.json"),
            ),
            num_threads=2,
        ),
        source_language="eng_Latn",
        target_language="por_Latn",
        max_source_tokens=64,
        max_new_tokens=128,
        split_text=True,
    )
    if not config.validate():
        raise RuntimeError(f"invalid MT config for {mt}")
    return sherpa_onnx.OfflineMachineTranslation(config)


# ---------------------------------------------------------------------------
# Voice-bin creation (mirror of VoiceCreator.kt)
# ---------------------------------------------------------------------------


def read_bin_header(bin_path: Path):
    with open(bin_path, "rb") as f:
        header = np.frombuffer(f.read(48), dtype=np.uint64)
    if header.size != 6:
        raise RuntimeError(f"binary header too small: {bin_path}")
    n, ttl_d1, ttl_d2, _n2, dp_d1, dp_d2 = [int(v) for v in header]
    return n, ttl_d1, ttl_d2, dp_d1, dp_d2


def read_bin_floats(bin_path: Path, offset: int, count: int) -> np.ndarray:
    with open(bin_path, "rb") as f:
        f.seek(offset)
        data = f.read(count * 4)
    arr = np.frombuffer(data, dtype=np.float32)
    if arr.size != count:
        raise RuntimeError(f"short read in {bin_path}: got {arr.size} of {count}")
    return arr.copy()


def write_bin(bin_path: Path, n: int, ttl_d1: int, ttl_d2: int,
              dp_d1: int, dp_d2: int, ttl: np.ndarray, dp: np.ndarray) -> None:
    header = np.array([n, ttl_d1, ttl_d2, n, dp_d1, dp_d2], dtype=np.uint64)
    with open(bin_path, "wb") as f:
        f.write(header.tobytes())
        f.write(ttl.astype(np.float32).tobytes())
        f.write(dp.astype(np.float32).tobytes())


def append_mixed_voice(bin_path: Path, weights: dict[int, float]) -> int:
    """Exact mirror of VoiceCreator.appendMixedVoice — weighted mix of base
    voices appended to the series bin. Returns the new voice's sid."""
    n, ttl_d1, ttl_d2, dp_d1, dp_d2 = read_bin_header(bin_path)
    ttl_elems = n * ttl_d1 * ttl_d2
    dp_elems = n * dp_d1 * dp_d2
    ttl = read_bin_floats(bin_path, 48, ttl_elems)
    dp = read_bin_floats(bin_path, 48 + ttl_elems * 4, dp_elems)

    wsum = float(sum(weights.values()))
    if wsum <= 0:
        raise RuntimeError("empty weights")
    for idx, w in weights.items():
        if not (0 <= idx < n):
            raise RuntimeError(f"invalid base voice index: {idx} (n={n})")
        if w <= 0:
            raise RuntimeError(f"non-positive weight for voice {idx}")

    new_ttl = np.zeros(ttl_d1 * ttl_d2, dtype=np.float32)
    new_dp = np.zeros(dp_d1 * dp_d2, dtype=np.float32)
    for idx, w in weights.items():
        norm = w / wsum
        off = idx * ttl_d1 * ttl_d2
        new_ttl += ttl[off:off + ttl_d1 * ttl_d2] * norm
        off_dp = idx * dp_d1 * dp_d2
        new_dp += dp[off_dp:off_dp + dp_d1 * dp_d2] * norm

    out_ttl = np.concatenate([ttl, new_ttl])
    out_dp = np.concatenate([dp, new_dp])
    new_n = n + 1
    write_bin(bin_path, new_n, ttl_d1, ttl_d2, dp_d1, dp_d2, out_ttl, out_dp)
    return n  # sid of the new voice


def default_recipe(gender: str, index: int, n_voices: int):
    """Mirror of DubbingPipeline.defaultRecipe."""
    if n_voices < 2:
        raise RuntimeError(f"bin has too few base voices: {n_voices}")
    female_pool = list(range(0, n_voices // 2))
    male_pool = list(range(n_voices // 2, n_voices))
    pool = female_pool if gender == "F" else male_pool
    if not pool:
        pool = list(range(n_voices))
    a = pool[index % len(pool)]
    b = pool[(index + 1) % len(pool)]
    return {a: 0.6, b: 0.4}


# ---------------------------------------------------------------------------
# Stage 2: extraction mirror
# ---------------------------------------------------------------------------


def extract_16k(ffmpeg: str, video_path: Path) -> np.ndarray:
    """Decode a video's first audio track to 16 kHz mono float32 via ffmpeg,
    mirroring AudioUtils.extractMono16k (same end state: float32 16 kHz mono,
    normalized to [-1, 1]).

    Decode to int16 PCM (not float32 wav): Python's wave module does not
    support IEEE-float wavs (format tag 3), so a `pcm_f32le` decode would fail
    with "unknown format: 3". Converting to float32 here is equivalent."""
    proc = subprocess.run(
        [ffmpeg, "-y", "-v", "error", "-i", str(video_path),
         "-ac", "1", "-ar", "16000", "-f", "wav", "-acodec", "pcm_s16le", "-"],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"ffmpeg decode failed: {proc.stderr.decode(errors='replace')[-2000:]}")
    import io
    import wave as _wave
    with _wave.open(io.BytesIO(proc.stdout), "rb") as w:
        n_frames = w.getnframes()
        channels = w.getnchannels()
        sampwidth = w.getsampwidth()
        assert channels == 1 and sampwidth == 2, (channels, sampwidth)
        raw = w.readframes(n_frames)
    if not raw:
        return np.array([], dtype=np.float32)
    samples = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
    return samples


# ---------------------------------------------------------------------------
# Stage 3: the pipeline
# ---------------------------------------------------------------------------


def run_pipeline(models_dir: Path, video_path: Path, ffmpeg: str, ffprobe: str, workdir: Path, stop_after=None):
    import sherpa_onnx

    report = {"stages": [], "errors": []}
    t0 = time.time()

    def stage(name):
        # context manager to time each stage
        class T:
            def __init__(self):
                self.t = time.time()
            def __enter__(self):
                return self
            def __exit__(self, *_):
                report["stages"].append((name, time.time() - self.t))
                log(f"  {name}: {report['stages'][-1][1]:.1f}s")
        return T()

    # --- preflight (mirror, informational) --------------------------------
    duration = probe_duration_sec(ffprobe, video_path)
    log(f"input: {video_path.name} ({duration:.1f}s)")
    signal_bytes = duration * SAMPLE_RATE * 4
    log(f"preflight: signal ~{signal_bytes / 1e6:.0f} MB (2x + 80 MB slack = {(2*signal_bytes + 80e6) / 1e6:.0f} MB required)")

    # --- decode -----------------------------------------------------------
    with stage("extract 16kHz mono"):
        samples = extract_16k(ffmpeg, video_path)
        if samples.size == 0:
            raise RuntimeError("decoded audio is empty")
        log(f"  decoded {samples.size / SAMPLE_RATE:.1f}s of 16 kHz audio ({samples.size} samples)")

    if stop_after == "extract-decode":
        return None
    # --- language probe (mirror: first 20s) --------------------------------
    with stage("language probe"):
        asr = build_asr(models_dir)
        probe_len = min(samples.size, SAMPLE_RATE * 20)
        probe = samples[:probe_len]
        st = asr.create_stream()
        st.accept_waveform(SAMPLE_RATE, probe)
        asr.decode_stream(st)
        result = st.result
        detected_lang = (result.lang or "en").strip() or "en"
        log(f"  detected source language: {detected_lang}")
    if stop_after == "language-probe":
        return None

    # --- diarization (mirror) ----------------------------------------------
    with stage("diarize"):
        diar = build_diarizer(models_dir)
        # The diarizer expects its own native rate; resample if needed (mirrors
        # python-api-examples/offline-speaker-diarization.py).
        diar_rate = getattr(diar, "sample_rate", SAMPLE_RATE) or SAMPLE_RATE
        if diar_rate != SAMPLE_RATE:
            src_len = int(round(samples.size * diar_rate / SAMPLE_RATE))
            diar_samples = resample_floats(samples, src_len)
            log(f"  diarizer native rate: {diar_rate} Hz (resampled {SAMPLE_RATE} -> {diar_rate})")
        else:
            diar_samples = samples
        # OfflineSpeakerDiarization.process returns an OfflineSpeakerDiarizationResult;
        # .sort_by_start_time() returns the list of segments (as the official examples do).
        segments = list(diar.process(diar_samples.tolist()).sort_by_start_time())
        unique_speakers = len({s.speaker for s in segments})
        log(f"  segments={len(segments)} speakers={unique_speakers}")
        DIAG_LIST.append(f"segments={len(segments)} speakers={unique_speakers}")
        for i, s in enumerate(segments):
            log(f"  seg[{i}] {s.start:.1f}-{s.end:.1f} speaker={s.speaker}")
            DIAG_LIST.append(f"seg[{i}] {s.start:.3f}-{s.end:.3f} speaker={s.speaker}")
        if not segments:
            raise RuntimeError("diarization produced no segments — nothing to transcribe")
    if stop_after == "diarize":
        return None

    # --- per-segment ASR (mirror) ------------------------------------------
    lines = []
    with stage("ASR per segment"):
        decoded = 0
        for idx, s in enumerate(segments):
            i0 = max(0, int(s.start * SAMPLE_RATE))
            i1 = min(samples.size, int(s.end * SAMPLE_RATE))
            if i1 - i0 < SAMPLE_RATE // 2:
                log(f"  segment {idx} ({s.start:.1f}-{s.end:.1f}): window too short, skipped")
                continue
            window = samples[i0:i1]
            log(f"  asr[{idx}] decoding window ({s.start:.1f}-{s.end:.1f}) {window.size/SAMPLE_RATE:.2f}s")
            st = asr.create_stream()
            st.accept_waveform(SAMPLE_RATE, window)
            try:
                asr.decode_stream(st)
            except Exception as e:
                DIAG_LIST.append(f"asr[{idx}] FAILED: {e!r}")
                raise RuntimeError(
                    f"ASR decode failed for segment {idx} "
                    f"({s.start:.1f}-{s.end:.1f}s, {int(s.end*SAMPLE_RATE - int(s.start*SAMPLE_RATE))} samples / "
                    f"{(int(s.end*SAMPLE_RATE)-int(s.start*SAMPLE_RATE))/SAMPLE_RATE:.2f}s): {e!r}"
                ) from e
            text = (st.result.text or "").strip()
            text = re.sub(r"\s+", " ", text)
            decoded += 1
            DIAG_LIST.append(f"asr[{idx}] {s.start:.3f}-{s.end:.3f} text={text!r}")
            if not text:
                log(f"  segment {idx} ({s.start:.1f}-{s.end:.1f}): no text, skipped")
            else:
                lines.append({"start": s.start, "end": s.end, "speaker": s.speaker,
                              "text": text})
                log(f"  [{s.speaker}] {s.start:.1f}-{s.end:.1f}s: {text!r}")
            if stop_after == "asr-first" and decoded >= 1:
                log("stopping after first ASR segment (--stop-after asr-first)")
                return None
        if not lines:
            raise RuntimeError("no speech detected — pipeline would have bailed")
        # mirror the app: drop the ASR reference before the next stage
        asr = None
    if stop_after == "asr":
        return None

    # --- embeddings + character creation (mirror) --------------------------
    series_dir = workdir / "series"
    series_dir.mkdir(exist_ok=True)
    series_bin = series_dir / "test.bin"
    preset_bin = models_dir / "sherpa-onnx-supertonic-3-tts-int8-2026-05-11" / "voice.bin"
    shutil.copy(preset_bin, series_bin)

    extractor = build_speaker_extractor(models_dir)

    characters: list[dict] = []

    def embedding_for(start: float, end: float):
        i0 = max(0, int(start * SAMPLE_RATE))
        i1 = min(samples.size, int(end * SAMPLE_RATE))
        if i1 <= i0 + 100:
            return None
        crop = samples[i0:i1]
        st = extractor.create_stream()
        st.accept_waveform(SAMPLE_RATE, crop)
        st.input_finished()
        emb = np.asarray(extractor.compute(st), dtype=np.float32)
        if emb.size == 0:
            return None
        return emb

    with stage("embeddings + characters"):
        for line in lines:
            emb = embedding_for(line["start"], line["end"])
            line["embedding"] = emb
            matched = None
            if emb is not None:
                best = -1.0
                for c in characters:
                    if c["embedding"] is None:
                        continue
                    sim = cosine(emb, c["embedding"])
                    if sim > best:
                        best = sim
                        matched = c
                if best < 0.55:
                    matched = None
            if matched is None:
                gender = "F" if len(characters) % 2 == 0 else "M"
                n_voices = read_bin_header(series_bin)[0]
                weights = default_recipe(gender, len(characters), n_voices)
                sid = append_mixed_voice(series_bin, weights)
                matched = {
                    "id": f"c{len(characters) + 1}",
                    "name": f"Personagem {len(characters) + 1} ({gender})",
                    "gender": gender,
                    "sid": sid,
                    "weights": weights,
                    "embedding": emb,
                }
                characters.append(matched)
                log(f"  new character {matched['name']} sid={sid} recipe={weights}")
            line["character_id"] = matched["id"]
            line["character"] = matched
        # mirror: drop the extractor reference before translation
        extractor = None
    if stop_after == "embeddings":
        return None

    # --- translation (mirror) ------------------------------------------------
    with stage("translation"):
        mt = build_translator(models_dir)

        def translate_line(text, source_lang):
            st = mt.create_stream()
            try:
                st.set_source_text(text)
                st.set_option("source_language", source_lang)
                mt.translate_stream(st)
                out = st.result.text.strip() if st.result.text else ""
                return out if out else None
            except Exception as t:
                log(f"  MT failed ({source_lang}): {t}")
                return None

        for i, line in enumerate(lines):
            pt = translate_line(line["text"], detected_lang)
            if pt is None and detected_lang.lower() != "en":
                pt = translate_line(line["text"], "en")
            line["text"] = pt if (pt and pt.strip()) else line["text"]
            log(f"  [{i}] {line['text']!r}")

        mt = None
    if stop_after == "translate":
        return None

    # --- TTS per line (mirror) ---------------------------------------------
    with stage("TTS"):
        tts = build_tts(models_dir, voice_bin=series_bin)
        char_by_id = {c["id"]: c for c in characters}
        clips = []
        mix_windows = []
        for i, line in enumerate(lines):
            c = char_by_id.get(line["character_id"])
            if c is None:
                continue
            gen = sherpa_onnx.GenerationConfig()
            gen.sid = int(c["sid"])
            gen.speed = 1.0
            # Supertonic needs the language in extra; the default English
            # would mispronounce Portuguese (mirrors DubbingPipeline.kt).
            gen.extra["lang"] = "pt"
            audio = tts.generate(text=line["text"], config=gen)
            target = max(0, int((line["end"] - line["start"]) * SAMPLE_RATE))
            clip = resample_floats(np.asarray(audio.samples, dtype=np.float32), target) if target > 0 else np.asarray(audio.samples, dtype=np.float32)
            clips.append(clip)
            mix_windows.append((line["start"], line["end"]))
            log(f"  [{i}] synth {len(clip) / SAMPLE_RATE:.2f}s for window {line['end'] - line['start']:.2f}s")

        tts = None
    if stop_after == "tts":
        return None

    # --- mix (mirror) ------------------------------------------------------
    with stage("mix"):
        mix = samples.copy()
        for (start_sec, end_sec), clip in zip(mix_windows, clips):
            start = max(0, int(start_sec * SAMPLE_RATE))
            end = min(mix.size, int(end_sec * SAMPLE_RATE))
            if end <= start:
                continue
            window = end - start
            for j in range(window):
                mix[start + j] *= 0.18
            n = min(clip.size, window)
            for j in range(n):
                mix[start + j] += clip[j]
        mix = np.clip(mix, -1.0, 1.0)
        log(f"  mix produced, window mixes applied; RMS={rms(mix):.3f}")
    if stop_after == "mix":
        return None

    # --- mux with the ORIGINAL video track (mirror) ------------------------
    with stage("mux"):
        dub_path = workdir / "dubbed_output.mp4"
        dub_wav = workdir / "dub_mix.wav"
        out_int = (np.clip(mix, -1.0, 1.0) * 32767).astype(np.int16)
        with wave.open(str(dub_wav), "wb") as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(SAMPLE_RATE)
            w.writeframes(out_int.tobytes())
        run([
            ffmpeg, "-y", "-v", "error",
            "-i", str(video_path),
            "-i", str(dub_wav),
            "-c:v", "copy",
            "-c:a", "aac", "-b:a", "96k",
            "-shortest",
            str(dub_path),
        ])
        # verify duration matches
        dub_dur = probe_duration_sec(ffprobe, dub_path)
        log(f"  dubbed {dub_path.name}: {dub_dur:.2f}s")
    if stop_after == "mux":
        return None

    # --- verification -------------------------------------------------------
    with stage("verify"):
        tracks = track_probe(ffprobe, dub_path)
        if "video" not in tracks:
            raise RuntimeError(f"dubbed video has no video track (tracks={tracks!r})")
        if stop_after == "verify-video-track":
            return None
        if "audio" not in tracks:
            raise RuntimeError(f"dubbed video has no audio track (tracks={tracks!r})")
        if stop_after == "verify-tracks":
            return None
        if abs(dub_dur - duration) > 1.5:
            raise RuntimeError(f"dubbed duration {dub_dur:.2f}s != input {duration:.2f}s")
        if stop_after == "verify-duration":
            return None

        dub_raw = extract_16k(ffmpeg, dub_path)
        dub_rms = rms(dub_raw)
        original_rms = rms(samples)
        # dub must be audible
        if dub_rms < 0.015:
            raise RuntimeError(f"dubbed audio is silent (RMS={dub_rms:.4f})")
        # The ducked-only mix (no new voice) is the right baseline: it is what
        # "original speech under 18% ducked level" looks like, and the dub must
        # differ from it by the amount of the new narration it actually added.
        ducked_only = samples.copy()
        for (start_sec, end_sec), _clip in zip(mix_windows, clips):
            start = max(0, int(start_sec * SAMPLE_RATE))
            end = min(ducked_only.size, int(end_sec * SAMPLE_RATE))
            if end > start:
                ducked_only[start:end] *= 0.18
        ducked_rms = rms(ducked_only)
        log(f"  tracks: {tracks}")
        DIAG_LIST.append(f"tracks={tracks!r}")
        log(f"  dub RMS={dub_rms:.3f} (original {original_rms:.3f}, ducked-only {ducked_rms:.3f})")
        DIAG_LIST.append(f"dub_rms={dub_rms:.4f} original_rms={original_rms:.4f} ducked_rms={ducked_rms:.4f}")
        if stop_after == "verify-rms-silent":
            return None
        if abs(dub_rms - ducked_rms) < 0.01:
            raise RuntimeError(
                f"dubbed audio is indistinguishable from the ducked source "
                f"(dub RMS={dub_rms:.4f}, ducked-only={ducked_rms:.4f})"
            )
        if stop_after == "verify-rms-differ":
            return None
        # decode-time sample alignment check: the dub should have ~the same length
        if abs(len(dub_raw) / SAMPLE_RATE - duration) > 1.0:
            raise RuntimeError(f"dub decoded {len(dub_raw)/SAMPLE_RATE:.2f}s != input {duration:.2f}s")

    report["lines"] = [{
        "start": l["start"], "end": l["end"], "text": l["text"],
        "character": l["character_id"],
    } for l in lines]
    report["characters"] = [c["name"] for c in characters]
    report["detected_lang"] = detected_lang
    report["duration_input"] = duration
    report["duration_dubbed"] = dub_dur
    report["num_segments"] = len(segments)
    report["unique_speakers"] = len({s.speaker for s in segments})
    report["total_seconds"] = time.time() - t0
    report["output_video"] = str(dub_path)
    return report


def cosine(a, b):
    a = np.asarray(a, dtype=np.float64)
    b = np.asarray(b, dtype=np.float64)
    dot = float(np.dot(a, b))
    na = float(np.sqrt(np.dot(a, a)))
    nb = float(np.sqrt(np.dot(b, b)))
    if na == 0 or nb == 0:
        return 0.0
    return dot / (na * nb)


DIAG_LIST = []


def main():
    ap = argparse.ArgumentParser(description="Real end-to-end Dubbr pipeline test")
    ap.add_argument("--workdir", type=Path, default=None,
                    help="work directory (default: a temp dir; use --keep-intermediates to keep it)")
    ap.add_argument("--artifacts", type=Path, default=None,
                    help="where to copy the dubbed video + log (default: artifacts/e2e-test/)")
    ap.add_argument("--ffmpeg", type=str, default=None)
    ap.add_argument("--ffprobe", type=str, default=None)
    ap.add_argument("--keep-intermediates", action="store_true")
    ap.add_argument("--skip-input-build", action="store_true",
                    help="reuse an existing pre-built input video (pass --existing-video)")
    ap.add_argument("--existing-video", type=Path, default=None,
                    help="path to an existing video to dub (if --skip-input-build)")
    ap.add_argument("--stop-after",
                    choices=["models", "input-build", "extract-decode", "language-probe",
                             "diarize", "asr-first", "asr", "embeddings", "translate", "tts",
                             "mix", "mux", "pipeline", "verify-video-track", "verify-tracks",
                             "verify-duration", "verify-rms-silent", "verify-rms-differ"],
                    default=None,
                    help="stop early for debugging (models, input-build, extract-language, diarize, "
                         "asr, embeddings, translate, tts, mix, mux, pipeline).")
    args = ap.parse_args()

    import sherpa_onnx

    ffmpeg = args.ffmpeg or ffmpeg_find()
    ffprobe = args.ffprobe or ffprobe_find()
    global ffprobe_global
    ffprobe_global = ffprobe

    tmp = workdir = args.workdir
    keep = args.keep_intermediates
    if workdir is None:
        workdir = Path(tempfile.mkdtemp(prefix="dubbr-e2e-"))
    workdir.mkdir(parents=True, exist_ok=True)
    artifacts = args.artifacts or (Path("artifacts") / "e2e-test")
    artifacts.mkdir(parents=True, exist_ok=True)
    log(f"workdir: {workdir}")

    # Track per-stage context so the diagnostic file (uploaded as a CI
    # artifact) is useful even when a stage fails. Run-level diagnostics
    # are appended to the module-global DIAG_LIST (run_pipeline also appends
    # its own entries) and written out in both PASS and FAIL paths below.
    global DIAG_LIST
    DIAG_LIST = []

    try:
        # ---- download/unpack models (exact bundles the app ships) -----------
        models_dir = ensure_models(workdir, ffmpeg)

        if args.stop_after == "models":
            log("stopping after model unpack (--stop-after models)")
            return 0

        # ---- stage 0: build the real test video -----------------------------
        preset_bin = models_dir / "sherpa-onnx-supertonic-3-tts-int8-2026-05-11" / "voice.bin"
        tts_preset = build_tts(models_dir)
        n_preset = tts_preset.num_speakers
        log(f"supertonic preset voice bin: {n_preset} base voices")

        # two distinct base voices as the two actors
        vA, vB = 0, n_preset // 2
        sentences = list(ACTOR_TEXTS)
        if args.skip_input_build:
            if not args.existing_video:
                raise RuntimeError("--skip-input-build requires --existing-video")
            video_path = args.existing_video
            log(f"using existing video: {video_path}")
        else:
            video_path = build_test_video(
                workdir, models_dir, ffmpeg, tts_preset, [vA, vB], sentences,
            )

        if args.stop_after == "input-build":
            log("stopping after stage-0 synthetic video (--stop-after input-build)")
            return 0

        # ---- run the real pipeline ------------------------------------------
        report = run_pipeline(models_dir, video_path, ffmpeg, ffprobe, workdir, args.stop_after)
        if report is None:
            return 0  # in-process early stop (--stop-after <stage>)

        if args.stop_after == "pipeline":
            log("stopping after the pipeline (--stop-after pipeline)")
            return 0

        # ---- artifacts ------------------------------------------------------
        dub_path = Path(report["output_video"])
        shutil.copy(video_path, artifacts / video_path.name)
        shutil.copy(dub_path, artifacts / dub_path.name)
        log(f"artifacts at {artifacts}")

        # print final report
        print()
        print("=" * 70)
        print("Dubbr end-to-end pipeline test — report")
        print("=" * 70)
        for name, secs in report["stages"]:
            print(f"  {name:28s} {secs:7.1f}s")
        print("-" * 70)
        print(f"  input duration        : {report['duration_input']:.1f}s")
        print(f"  dubbed duration       : {report['duration_dubbed']:.1f}s")
        print(f"  detected language     : {report['detected_lang']}")
        print(f"  segments / speakers   : {report['num_segments']} / {report['unique_speakers']}")
        print(f"  translated lines      : {len(report['lines'])}")
        for ln in report["lines"]:
            print(f"    [{ln['start']:.1f}-{ln['end']:.1f}] {ln['text']!r}")
        print(f"  characters created    : {report['characters']}")
        print(f"  output                : {artifacts / dub_path.name}")
        print("=" * 70)
        print("RESULT: PASS")
        try:
            (Path(artifacts) / "diagnostic.log").write_text("\n".join(DIAG_LIST) + "\n")
        except Exception:
            pass
        return 0

    except Exception as t:
        print()
        print("=" * 70, file=sys.stderr)
        print(f"RESULT: FAIL — {t}", file=sys.stderr)
        import traceback
        traceback.print_exc()
        print("=" * 70, file=sys.stderr)
        try:
            DIAG_LIST.append(f"FAIL: {t!r}")
        except Exception:
            pass
        try:
            (Path(artifacts) / "diagnostic.log").write_text("\n".join(DIAG_LIST) + "\n")
        except Exception:
            pass
        return 1
    finally:
        if not keep and workdir is not None and workdir.name.startswith("dubbr-e2e-"):
            shutil.rmtree(workdir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
