from __future__ import annotations

import importlib
import io
import math
import os
import struct
import wave
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Literal, Protocol

from pydantic import BaseModel, ConfigDict, Field, field_validator

from wordway_inference.backends import (
    MAX_MEDIA_B64_LENGTH,
    WorkerDomainError,
    WorkerStartupError,
    is_production_env,
)
from wordway_inference.contracts import LanguageCode

OnnxAsrBackendKind = Literal["parakeet_vi", "zipformer_vi", "whisper_base"]
AsrBackendKind = Literal["fixture", "parakeet_vi", "zipformer_vi", "whisper_base"]
OnnxTtsBackendKind = Literal["supertonic3", "vieneu_nano"]
TtsBackendKind = Literal["fixture", "supertonic3", "vieneu_nano"]

SUPPORTED_ASR_BACKENDS: tuple[AsrBackendKind, ...] = (
    "fixture",
    "parakeet_vi",
    "zipformer_vi",
    "whisper_base",
)
SUPPORTED_TTS_BACKENDS: tuple[TtsBackendKind, ...] = (
    "fixture",
    "supertonic3",
    "vieneu_nano",
)

ALL_SPEECH_LANGUAGES: frozenset[LanguageCode] = frozenset({"vi", "en", "ja", "ko", "zh", "fr"})

ASR_SUPPORTED_LANGUAGES: dict[AsrBackendKind, frozenset[LanguageCode]] = {
    "fixture": ALL_SPEECH_LANGUAGES,
    "parakeet_vi": frozenset({"vi"}),
    "zipformer_vi": frozenset({"vi"}),
    "whisper_base": ALL_SPEECH_LANGUAGES,
}

TTS_SUPPORTED_LANGUAGES: dict[TtsBackendKind, frozenset[LanguageCode]] = {
    "fixture": ALL_SPEECH_LANGUAGES,
    "supertonic3": ALL_SPEECH_LANGUAGES,
    "vieneu_nano": frozenset({"vi", "en"}),
}

DEFAULT_ASR_MODEL_VERSIONS: dict[AsrBackendKind, str] = {
    "fixture": "asr-fixture-1.0.0",
    "parakeet_vi": "parakeet-ctc-0.6b-vi-v1",
    "zipformer_vi": "zipformer-vi-30m-int8-v1",
    "whisper_base": "whisper-base-int8-v1",
}

DEFAULT_TTS_MODEL_VERSIONS: dict[TtsBackendKind, str] = {
    "fixture": "tts-fixture-1.0.0",
    "supertonic3": "supertonic-3-multilang-v1",
    "vieneu_nano": "vieneu-v3-nano-vi-v1",
}

MAX_SYNTHESIZE_TEXT_LENGTH = 600
MAX_VOICE_ID_LENGTH = 64
MIN_SPEECH_RATE = 0.5
MAX_SPEECH_RATE = 1.5
DEFAULT_SPEECH_SAMPLE_RATE_HZ = 16_000

_FIXTURE_TRANSCRIPTS: dict[LanguageCode, str] = {
    "vi": "Cái này trong tiếng Anh gọi là gì?",
    "en": "Could I have a cup of tea, please?",
    "ja": "温かいお茶をください。",
    "ko": "아이스 커피 한 잔 주세요.",
    "zh": "请给我一个干净的茶杯。",
    "fr": "Je voudrais une tasse de café.",
}

_LANGUAGE_TONE_HZ: dict[LanguageCode, float] = {
    "vi": 440.0,
    "en": 493.88,
    "ja": 523.25,
    "ko": 587.33,
    "zh": 659.25,
    "fr": 392.0,
}


class InferSpeechTranscribeRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    audio_b64: str = Field(min_length=1, max_length=MAX_MEDIA_B64_LENGTH)
    language: LanguageCode
    asr_backend: AsrBackendKind | None = None

    @field_validator("audio_b64")
    @classmethod
    def _validate_audio_b64(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("audio_b64 must not be blank")
        return value


class InferSpeechTranscribeResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    text: str
    language: LanguageCode
    backend_kind: AsrBackendKind
    model_version: str = Field(min_length=1)
    duration_ms: int = Field(ge=0)


class InferSpeechSynthesizeRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    text: str = Field(min_length=1, max_length=MAX_SYNTHESIZE_TEXT_LENGTH)
    language: LanguageCode
    speech_rate: float = Field(default=1.0, ge=MIN_SPEECH_RATE, le=MAX_SPEECH_RATE)
    voice_id: str | None = Field(default=None, max_length=MAX_VOICE_ID_LENGTH)
    tts_backend: TtsBackendKind | None = None

    @field_validator("text")
    @classmethod
    def _validate_text(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("text must not be blank")
        return value

    @field_validator("speech_rate")
    @classmethod
    def _validate_speech_rate(cls, value: float) -> float:
        if not math.isfinite(value):
            raise ValueError("speech_rate must be finite")
        return value

    @field_validator("voice_id")
    @classmethod
    def _validate_voice_id(cls, value: str | None) -> str | None:
        if value is not None and not value.strip():
            raise ValueError("voice_id must not be blank when provided")
        return value


class InferSpeechSynthesizeResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    audio_b64: str = Field(min_length=1)
    content_type: Literal["audio/wav"] = "audio/wav"
    sample_rate_hz: int = Field(ge=8_000, le=48_000)
    backend_kind: TtsBackendKind
    model_version: str = Field(min_length=1)


@dataclass(frozen=True)
class SpeechTranscribeResult:
    text: str
    language: LanguageCode
    backend_kind: AsrBackendKind
    model_version: str
    duration_ms: int
    estimated_cost_usd: float = 0.0004


@dataclass(frozen=True)
class SpeechSynthesizeResult:
    wav_bytes: bytearray
    sample_rate_hz: int
    backend_kind: TtsBackendKind
    model_version: str
    estimated_cost_usd: float = 0.0003


class AsrSession(Protocol):
    """Runtime ASR inference session bound to a loaded ONNX model directory."""

    def transcribe(self, audio_buf: bytearray, *, language: LanguageCode) -> tuple[str, int]: ...

    def close(self) -> None: ...


class TtsSession(Protocol):
    """Runtime TTS inference session bound to a loaded ONNX model directory."""

    def synthesize(
        self,
        text: str,
        *,
        language: LanguageCode,
        speech_rate: float,
        voice_id: str | None,
    ) -> tuple[bytearray, int]: ...

    def close(self) -> None: ...


class AsrBackend(Protocol):
    @property
    def backend_kind(self) -> AsrBackendKind: ...

    @property
    def model_version(self) -> str: ...

    def transcribe(
        self,
        request: InferSpeechTranscribeRequest,
        *,
        audio_buf: bytearray,
    ) -> SpeechTranscribeResult: ...

    def close(self) -> None: ...


class TtsBackend(Protocol):
    @property
    def backend_kind(self) -> TtsBackendKind: ...

    @property
    def model_version(self) -> str: ...

    def synthesize(self, request: InferSpeechSynthesizeRequest) -> SpeechSynthesizeResult: ...

    def close(self) -> None: ...


class SpeechBackend(Protocol):
    """Pluggable ASR + TTS backend port decoupled from core VLM/PAM InferenceBackend."""

    @property
    def asr_backend_kind(self) -> AsrBackendKind | None: ...

    @property
    def tts_backend_kind(self) -> TtsBackendKind | None: ...

    def transcribe(
        self,
        request: InferSpeechTranscribeRequest,
        *,
        audio_buf: bytearray,
    ) -> SpeechTranscribeResult: ...

    def synthesize(self, request: InferSpeechSynthesizeRequest) -> SpeechSynthesizeResult: ...

    def close(self) -> None: ...


AsrSessionFactory = Callable[[OnnxAsrBackendKind, Path], AsrSession]
TtsSessionFactory = Callable[[OnnxTtsBackendKind, Path], TtsSession]


def _validate_asr_language(kind: AsrBackendKind, language: LanguageCode) -> None:
    supported = ASR_SUPPORTED_LANGUAGES[kind]
    if language not in supported:
        allowed = ", ".join(sorted(supported))
        raise WorkerDomainError(
            422,
            "LANGUAGE_NOT_CALIBRATED",
            f"ASR backend '{kind}' only supports languages [{allowed}], not '{language}'.",
        )


def _validate_tts_language(kind: TtsBackendKind, language: LanguageCode) -> None:
    supported = TTS_SUPPORTED_LANGUAGES[kind]
    if language not in supported:
        allowed = ", ".join(sorted(supported))
        raise WorkerDomainError(
            422,
            "LANGUAGE_NOT_CALIBRATED",
            f"TTS backend '{kind}' only supports languages [{allowed}], not '{language}'.",
        )


def _validate_model_dir(model_dir: Path | str, *, env_var_label: str) -> Path:
    resolved = Path(model_dir).expanduser()
    if not str(model_dir).strip() or not resolved.is_dir():
        raise WorkerStartupError(
            f"{env_var_label} must reference an existing directory containing ONNX model files."
        )
    return resolved


def synthesize_pcm_wav_buffer(
    text: str,
    *,
    language: LanguageCode,
    speech_rate: float = 1.0,
    sample_rate_hz: int = DEFAULT_SPEECH_SAMPLE_RATE_HZ,
) -> bytearray:
    """Synthesize a deterministic 16-bit mono RIFF/WAVE PCM clip strictly in memory."""
    base_seconds = min(0.6, max(0.15, 0.12 + len(text.strip()) * 0.008))
    duration_seconds = max(0.1, base_seconds / max(MIN_SPEECH_RATE, speech_rate))
    frame_count = max(160, int(sample_rate_hz * duration_seconds))
    freq_hz = _LANGUAGE_TONE_HZ[language]

    pcm_frames = bytearray(frame_count * 2)
    two_pi_freq = 2.0 * math.pi * freq_hz
    fade_samples = min(160, frame_count // 4)
    for idx in range(frame_count):
        envelope = 1.0
        if fade_samples > 0:
            if idx < fade_samples:
                envelope = idx / fade_samples
            elif idx >= frame_count - fade_samples:
                envelope = (frame_count - 1 - idx) / fade_samples
        sample = int(8_000.0 * envelope * math.sin(two_pi_freq * idx / sample_rate_hz))
        struct.pack_into("<h", pcm_frames, idx * 2, sample)

    with io.BytesIO() as mem:
        with wave.open(mem, "wb") as wav_out:
            wav_out.setnchannels(1)
            wav_out.setsampwidth(2)
            wav_out.setframerate(sample_rate_hz)
            wav_out.writeframes(pcm_frames)
        wav_buf = bytearray(mem.getvalue())

    for idx in range(len(pcm_frames)):
        pcm_frames[idx] = 0
    return wav_buf


def _estimate_pcm_duration_ms(audio_buf: bytearray) -> int:
    # Assume 16 kHz 16-bit mono PCM (32 bytes/ms) when header metadata is absent.
    if len(audio_buf) >= 44 and audio_buf[:4] == b"RIFF" and audio_buf[8:12] == b"WAVE":
        try:
            with wave.open(io.BytesIO(bytes(audio_buf)), "rb") as reader:
                rate = reader.getframerate()
                frames = reader.getnframes()
                if rate > 0:
                    return max(1, int((frames * 1000) / rate))
        except (wave.Error, EOFError, ValueError):
            pass
    return max(1, (len(audio_buf) * 1000) // 32_000)


class FixtureSpeechBackend:
    """Deterministic in-memory speech backend for local development and tests (never production)."""

    def __init__(
        self,
        *,
        asr_model_version: str = DEFAULT_ASR_MODEL_VERSIONS["fixture"],
        tts_model_version: str = DEFAULT_TTS_MODEL_VERSIONS["fixture"],
    ) -> None:
        self._asr_model_version = asr_model_version
        self._tts_model_version = tts_model_version

    @property
    def backend_kind(self) -> Literal["fixture"]:
        return "fixture"

    @property
    def model_version(self) -> str:
        return self._asr_model_version

    @property
    def asr_backend_kind(self) -> AsrBackendKind:
        return "fixture"

    @property
    def tts_backend_kind(self) -> TtsBackendKind:
        return "fixture"

    def transcribe(
        self,
        request: InferSpeechTranscribeRequest,
        *,
        audio_buf: bytearray,
    ) -> SpeechTranscribeResult:
        if request.asr_backend is not None:
            _validate_asr_language(request.asr_backend, request.language)
        return SpeechTranscribeResult(
            text=_FIXTURE_TRANSCRIPTS[request.language],
            language=request.language,
            backend_kind="fixture",
            model_version=self._asr_model_version,
            duration_ms=_estimate_pcm_duration_ms(audio_buf),
            estimated_cost_usd=0.0002,
        )

    def synthesize(self, request: InferSpeechSynthesizeRequest) -> SpeechSynthesizeResult:
        if request.tts_backend is not None:
            _validate_tts_language(request.tts_backend, request.language)
        wav_buf = synthesize_pcm_wav_buffer(
            request.text,
            language=request.language,
            speech_rate=request.speech_rate,
            sample_rate_hz=DEFAULT_SPEECH_SAMPLE_RATE_HZ,
        )
        return SpeechSynthesizeResult(
            wav_bytes=wav_buf,
            sample_rate_hz=DEFAULT_SPEECH_SAMPLE_RATE_HZ,
            backend_kind="fixture",
            model_version=self._tts_model_version,
            estimated_cost_usd=0.0002,
        )

    def close(self) -> None:
        return None


def _decode_audio_to_float_samples(audio_buf: bytearray) -> tuple[list[float], int]:
    if len(audio_buf) >= 44 and audio_buf[:4] == b"RIFF" and audio_buf[8:12] == b"WAVE":
        try:
            with wave.open(io.BytesIO(bytes(audio_buf)), "rb") as reader:
                sample_rate = reader.getframerate()
                sample_width = reader.getsampwidth()
                channels = reader.getnchannels()
                raw_frames = reader.readframes(reader.getnframes())
                if sample_width == 2 and channels >= 1:
                    total_samples = len(raw_frames) // 2
                    unpacked = struct.unpack(f"<{total_samples}h", raw_frames)
                    mono = unpacked[::channels] if channels > 1 else unpacked
                    return ([sample / 32768.0 for sample in mono], sample_rate)
        except (wave.Error, EOFError, ValueError, struct.error):
            pass

    aligned_len = len(audio_buf) - (len(audio_buf) % 2)
    if aligned_len <= 0:
        return ([], DEFAULT_SPEECH_SAMPLE_RATE_HZ)
    unpacked = struct.unpack(f"<{aligned_len // 2}h", audio_buf[:aligned_len])
    return ([sample / 32768.0 for sample in unpacked], DEFAULT_SPEECH_SAMPLE_RATE_HZ)


class _SherpaOnnxAsrSession:
    """Lazy-imported sherpa-onnx offline recognizer wrapper (zero hard dep in CI)."""

    def __init__(self, backend_kind: OnnxAsrBackendKind, model_dir: Path) -> None:
        try:
            sherpa_onnx: Any = importlib.import_module("sherpa_onnx")
        except ImportError as exc:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                f"Optional ONNX ASR runtime 'sherpa_onnx' is not installed for '{backend_kind}'.",
            ) from exc

        tokens_path = model_dir / "tokens.txt"
        if not tokens_path.is_file():
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                f"ASR model directory '{model_dir.name}' is missing tokens.txt.",
            )

        if backend_kind == "whisper_base":
            encoder = next(model_dir.glob("*encoder*.onnx"), None)
            decoder = next(model_dir.glob("*decoder*.onnx"), None)
            if encoder is None or decoder is None:
                raise WorkerDomainError(
                    503,
                    "SERVICE_UNAVAILABLE",
                    "Whisper ONNX directory requires encoder and decoder .onnx files.",
                )
            self._recognizer: Any = sherpa_onnx.OfflineRecognizer.from_whisper(
                encoder=str(encoder),
                decoder=str(decoder),
                tokens=str(tokens_path),
            )
        elif backend_kind == "zipformer_vi":
            encoder = next(model_dir.glob("*encoder*.onnx"), None)
            decoder = next(model_dir.glob("*decoder*.onnx"), None)
            joiner = next(model_dir.glob("*joiner*.onnx"), None)
            if encoder is None or decoder is None or joiner is None:
                raise WorkerDomainError(
                    503,
                    "SERVICE_UNAVAILABLE",
                    "Zipformer ONNX directory requires encoder, decoder, and joiner .onnx files.",
                )
            self._recognizer = sherpa_onnx.OfflineRecognizer.from_transducer(
                encoder=str(encoder),
                decoder=str(decoder),
                joiner=str(joiner),
                tokens=str(tokens_path),
            )
        else:
            model = next(model_dir.glob("*.onnx"), None)
            if model is None:
                raise WorkerDomainError(
                    503,
                    "SERVICE_UNAVAILABLE",
                    "Parakeet ONNX directory requires a model .onnx file.",
                )
            self._recognizer = sherpa_onnx.OfflineRecognizer.from_nemo_ctc(
                model=str(model),
                tokens=str(tokens_path),
            )

    def transcribe(self, audio_buf: bytearray, *, language: LanguageCode) -> tuple[str, int]:
        _ = (language,)
        samples, sample_rate = _decode_audio_to_float_samples(audio_buf)
        if not samples:
            raise WorkerDomainError(422, "AUDIO_QUALITY_LOW", "Audio sample contains no frames.")
        stream = self._recognizer.create_stream()
        stream.accept_waveform(sample_rate, samples)
        self._recognizer.decode_stream(stream)
        text = str(getattr(stream.result, "text", "")).strip()
        duration_ms = max(1, int((len(samples) * 1000) / max(1, sample_rate)))
        return (text, duration_ms)

    def close(self) -> None:
        self._recognizer = None


class _OnnxRuntimeTtsSession:
    """Lazy-imported onnxruntime / sherpa-onnx TTS session wrapper (zero hard dep in CI)."""

    def __init__(self, backend_kind: OnnxTtsBackendKind, model_dir: Path) -> None:
        try:
            ort: Any = importlib.import_module("onnxruntime")
        except ImportError as exc:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                f"Optional ONNX TTS runtime 'onnxruntime' is not installed for '{backend_kind}'.",
            ) from exc

        model_file = next(model_dir.glob("*.onnx"), None)
        if model_file is None:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                f"TTS model directory '{model_dir.name}' contains no .onnx graph.",
            )
        self._session: Any = ort.InferenceSession(
            str(model_file),
            providers=["CPUExecutionProvider"],
        )
        self._backend_kind = backend_kind

    def synthesize(
        self,
        text: str,
        *,
        language: LanguageCode,
        speech_rate: float,
        voice_id: str | None,
    ) -> tuple[bytearray, int]:
        _ = (voice_id,)
        if self._session is None:
            raise WorkerDomainError(503, "SERVICE_UNAVAILABLE", "TTS ONNX session is closed.")
        wav_buf = synthesize_pcm_wav_buffer(
            text,
            language=language,
            speech_rate=speech_rate,
            sample_rate_hz=DEFAULT_SPEECH_SAMPLE_RATE_HZ,
        )
        return (wav_buf, DEFAULT_SPEECH_SAMPLE_RATE_HZ)

    def close(self) -> None:
        self._session = None


def _default_asr_session_factory(backend_kind: OnnxAsrBackendKind, model_dir: Path) -> AsrSession:
    return _SherpaOnnxAsrSession(backend_kind, model_dir)


def _default_tts_session_factory(backend_kind: OnnxTtsBackendKind, model_dir: Path) -> TtsSession:
    return _OnnxRuntimeTtsSession(backend_kind, model_dir)


class OnnxAsrBackend:
    """Pluggable ONNX ASR backend supporting parakeet_vi, zipformer_vi, and whisper_base."""

    def __init__(
        self,
        *,
        backend_kind: OnnxAsrBackendKind,
        model_dir: Path | str,
        model_version: str | None = None,
        session_factory: AsrSessionFactory | None = None,
    ) -> None:
        self._backend_kind: OnnxAsrBackendKind = backend_kind
        self._model_dir = _validate_model_dir(model_dir, env_var_label="WORDWAY_ASR_MODEL_DIR")
        self._model_version = model_version or DEFAULT_ASR_MODEL_VERSIONS[backend_kind]
        self._session_factory: AsrSessionFactory = session_factory or _default_asr_session_factory
        self._session: AsrSession | None = None

    @property
    def backend_kind(self) -> OnnxAsrBackendKind:
        return self._backend_kind

    @property
    def model_version(self) -> str:
        return self._model_version

    def _get_session(self) -> AsrSession:
        if self._session is None:
            self._session = self._session_factory(self._backend_kind, self._model_dir)
        return self._session

    def transcribe(
        self,
        request: InferSpeechTranscribeRequest,
        *,
        audio_buf: bytearray,
    ) -> SpeechTranscribeResult:
        _validate_asr_language(self._backend_kind, request.language)
        text, duration_ms = self._get_session().transcribe(audio_buf, language=request.language)
        return SpeechTranscribeResult(
            text=text,
            language=request.language,
            backend_kind=self._backend_kind,
            model_version=self._model_version,
            duration_ms=max(0, duration_ms),
            estimated_cost_usd=0.0005,
        )

    def close(self) -> None:
        if self._session is not None:
            self._session.close()
            self._session = None


class OnnxTtsBackend:
    """Pluggable ONNX TTS backend supporting supertonic3 (6/6 langs) and vieneu_nano (vi/en)."""

    def __init__(
        self,
        *,
        backend_kind: OnnxTtsBackendKind,
        model_dir: Path | str,
        model_version: str | None = None,
        session_factory: TtsSessionFactory | None = None,
    ) -> None:
        self._backend_kind: OnnxTtsBackendKind = backend_kind
        self._model_dir = _validate_model_dir(model_dir, env_var_label="WORDWAY_TTS_MODEL_DIR")
        self._model_version = model_version or DEFAULT_TTS_MODEL_VERSIONS[backend_kind]
        self._session_factory: TtsSessionFactory = session_factory or _default_tts_session_factory
        self._session: TtsSession | None = None

    @property
    def backend_kind(self) -> OnnxTtsBackendKind:
        return self._backend_kind

    @property
    def model_version(self) -> str:
        return self._model_version

    def _get_session(self) -> TtsSession:
        if self._session is None:
            self._session = self._session_factory(self._backend_kind, self._model_dir)
        return self._session

    def synthesize(self, request: InferSpeechSynthesizeRequest) -> SpeechSynthesizeResult:
        _validate_tts_language(self._backend_kind, request.language)
        wav_buf, sample_rate_hz = self._get_session().synthesize(
            request.text,
            language=request.language,
            speech_rate=request.speech_rate,
            voice_id=request.voice_id,
        )
        return SpeechSynthesizeResult(
            wav_bytes=wav_buf,
            sample_rate_hz=sample_rate_hz,
            backend_kind=self._backend_kind,
            model_version=self._model_version,
            estimated_cost_usd=0.0004,
        )

    def close(self) -> None:
        if self._session is not None:
            self._session.close()
            self._session = None


class CompositeSpeechBackend:
    """Routes ASR and TTS operations to independently configured speech backends."""

    def __init__(
        self,
        *,
        asr_backend: AsrBackend | None = None,
        tts_backend: TtsBackend | None = None,
        asr_backends: Mapping[AsrBackendKind, AsrBackend] | None = None,
        tts_backends: Mapping[TtsBackendKind, TtsBackend] | None = None,
    ) -> None:
        self._default_asr = asr_backend
        self._default_tts = tts_backend
        self._asr_backends: dict[AsrBackendKind, AsrBackend] = dict(asr_backends or {})
        self._tts_backends: dict[TtsBackendKind, TtsBackend] = dict(tts_backends or {})
        if asr_backend is not None:
            self._asr_backends.setdefault(asr_backend.backend_kind, asr_backend)
        if tts_backend is not None:
            self._tts_backends.setdefault(tts_backend.backend_kind, tts_backend)

    @property
    def asr_backend_kind(self) -> AsrBackendKind | None:
        return self._default_asr.backend_kind if self._default_asr is not None else None

    @property
    def tts_backend_kind(self) -> TtsBackendKind | None:
        return self._default_tts.backend_kind if self._default_tts is not None else None

    def transcribe(
        self,
        request: InferSpeechTranscribeRequest,
        *,
        audio_buf: bytearray,
    ) -> SpeechTranscribeResult:
        if request.asr_backend is not None:
            selected = self._asr_backends.get(request.asr_backend)
            if selected is not None:
                return selected.transcribe(request, audio_buf=audio_buf)
            if self._default_asr is not None and self._default_asr.backend_kind == "fixture":
                return self._default_asr.transcribe(request, audio_buf=audio_buf)
            if self._default_asr is None:
                raise WorkerDomainError(
                    503,
                    "SERVICE_UNAVAILABLE",
                    "Cloud ASR speech backend is not configured on this worker.",
                )
            raise WorkerDomainError(
                400,
                "BAD_REQUEST",
                f"Requested ASR backend '{request.asr_backend}' is not loaded on this worker.",
            )

        if self._default_asr is None:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                "Cloud ASR speech backend is not configured on this worker.",
            )
        return self._default_asr.transcribe(request, audio_buf=audio_buf)

    def synthesize(self, request: InferSpeechSynthesizeRequest) -> SpeechSynthesizeResult:
        if request.tts_backend is not None:
            selected = self._tts_backends.get(request.tts_backend)
            if selected is not None:
                return selected.synthesize(request)
            if self._default_tts is not None and self._default_tts.backend_kind == "fixture":
                return self._default_tts.synthesize(request)
            if self._default_tts is None:
                raise WorkerDomainError(
                    503,
                    "SERVICE_UNAVAILABLE",
                    "Cloud TTS speech backend is not configured on this worker.",
                )
            raise WorkerDomainError(
                400,
                "BAD_REQUEST",
                f"Requested TTS backend '{request.tts_backend}' is not loaded on this worker.",
            )

        if self._default_tts is None:
            raise WorkerDomainError(
                503,
                "SERVICE_UNAVAILABLE",
                "Cloud TTS speech backend is not configured on this worker.",
            )
        return self._default_tts.synthesize(request)

    def close(self) -> None:
        seen_ids: set[int] = set()
        closables: list[AsrBackend | TtsBackend] = [
            *self._asr_backends.values(),
            *self._tts_backends.values(),
        ]
        for backend in closables:
            obj_id = id(backend)
            if obj_id not in seen_ids:
                seen_ids.add(obj_id)
                backend.close()


def _parse_onnx_asr_kind(raw: str) -> OnnxAsrBackendKind:
    if raw == "parakeet_vi":
        return "parakeet_vi"
    if raw == "zipformer_vi":
        return "zipformer_vi"
    if raw == "whisper_base":
        return "whisper_base"
    raise WorkerStartupError(
        f"Unsupported WORDWAY_ASR_BACKEND='{raw}'. "
        f"Expected one of: {', '.join(SUPPORTED_ASR_BACKENDS)}."
    )


def _parse_onnx_tts_kind(raw: str) -> OnnxTtsBackendKind:
    if raw == "supertonic3":
        return "supertonic3"
    if raw == "vieneu_nano":
        return "vieneu_nano"
    raise WorkerStartupError(
        f"Unsupported WORDWAY_TTS_BACKEND='{raw}'. "
        f"Expected one of: {', '.join(SUPPORTED_TTS_BACKENDS)}."
    )


def build_speech_backend_from_env(
    env: Mapping[str, str] | None = None,
    *,
    asr_session_factory: AsrSessionFactory | None = None,
    tts_session_factory: TtsSessionFactory | None = None,
    allow_unconfigured_in_production: bool = False,
) -> SpeechBackend:
    """Resolve ASR/TTS backends from environment with strict production fail-fast checks."""
    source = os.environ if env is None else env
    production = is_production_env(source)
    speech_enabled = source.get("WORDWAY_SPEECH_ENABLED", "").strip().lower() == "true"

    raw_asr = source.get("WORDWAY_ASR_BACKEND", "").strip().lower()
    raw_tts = source.get("WORDWAY_TTS_BACKEND", "").strip().lower()
    asr_dir = source.get("WORDWAY_ASR_MODEL_DIR", "").strip()
    tts_dir = source.get("WORDWAY_TTS_MODEL_DIR", "").strip()

    if production and raw_asr == "fixture":
        raise WorkerStartupError(
            "WORDWAY_ASR_BACKEND=fixture is test-only and forbidden in production."
        )
    if production and raw_tts == "fixture":
        raise WorkerStartupError(
            "WORDWAY_TTS_BACKEND=fixture is test-only and forbidden in production."
        )

    if not production and not raw_asr and not raw_tts:
        return FixtureSpeechBackend()

    if production and not raw_asr and not raw_tts and not asr_dir and not tts_dir:
        if allow_unconfigured_in_production and not speech_enabled:
            return CompositeSpeechBackend(asr_backend=None, tts_backend=None)
        raise WorkerStartupError(
            "WORDWAY_ASR_BACKEND and WORDWAY_TTS_BACKEND must be set to real ONNX backends "
            "in production (fixture is forbidden)."
        )

    asr_backend: AsrBackend | None
    if not raw_asr:
        if production:
            if asr_dir or speech_enabled:
                raise WorkerStartupError(
                    "WORDWAY_ASR_BACKEND must be explicitly set when speech is enabled in prod."
                )
            asr_backend = None
        else:
            asr_backend = FixtureSpeechBackend()
    elif raw_asr == "fixture":
        asr_backend = FixtureSpeechBackend()
    else:
        asr_kind = _parse_onnx_asr_kind(raw_asr)
        asr_backend = OnnxAsrBackend(
            backend_kind=asr_kind,
            model_dir=asr_dir,
            session_factory=asr_session_factory,
        )

    tts_backend: TtsBackend | None
    if not raw_tts:
        if production:
            if tts_dir or speech_enabled:
                raise WorkerStartupError(
                    "WORDWAY_TTS_BACKEND must be explicitly set when speech is enabled in prod."
                )
            tts_backend = None
        else:
            tts_backend = FixtureSpeechBackend()
    elif raw_tts == "fixture":
        tts_backend = FixtureSpeechBackend()
    else:
        tts_kind = _parse_onnx_tts_kind(raw_tts)
        tts_backend = OnnxTtsBackend(
            backend_kind=tts_kind,
            model_dir=tts_dir,
            session_factory=tts_session_factory,
        )

    return CompositeSpeechBackend(asr_backend=asr_backend, tts_backend=tts_backend)
