from __future__ import annotations

import base64
import io
import json
import struct
import sys
import types
import wave
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient
from pydantic import ValidationError

from wordway_inference.backends import WorkerDomainError, WorkerStartupError
from wordway_inference.contracts import LanguageCode
from wordway_inference.pipeline import (
    StatelessInferenceWorker,
    create_inference_app,
    create_worker_from_env,
)
from wordway_inference.speech import (
    AsrBackendKind,
    CompositeSpeechBackend,
    FixtureSpeechBackend,
    InferSpeechSynthesizeRequest,
    InferSpeechTranscribeRequest,
    OnnxAsrBackend,
    OnnxAsrBackendKind,
    OnnxTtsBackend,
    SpeechSynthesizeResult,
    SpeechTranscribeResult,
    TtsBackendKind,
    _OnnxRuntimeTtsSession,
    _SherpaOnnxAsrSession,
    build_speech_backend_from_env,
    encode_pcm_samples_to_wav,
    synthesize_pcm_wav_buffer,
)
from wordway_inference.worker import WorkerConfig

ALL_LANGUAGES: tuple[LanguageCode, ...] = ("vi", "en", "ja", "ko", "zh", "fr")


class _StubAsrSession:
    def __init__(self, label: str) -> None:
        self.label = label
        self.closed = False
        self.seen_buffers: list[bytearray] = []

    def transcribe(self, audio_buf: bytearray, *, language: LanguageCode) -> tuple[str, int]:
        self.seen_buffers.append(audio_buf)
        assert any(byte != 0 for byte in audio_buf)
        return (f"{self.label}:{language}:transcript", 420)

    def close(self) -> None:
        self.closed = True


class _StubTtsSession:
    def __init__(self, label: str) -> None:
        self.label = label
        self.closed = False
        self.emitted_buffers: list[bytearray] = []
        self.seen_voice_ids: list[str | None] = []

    def synthesize(
        self,
        text: str,
        *,
        language: LanguageCode,
        speech_rate: float,
        voice_id: str | None,
    ) -> tuple[bytearray, int]:
        self.seen_voice_ids.append(voice_id)
        wav = synthesize_pcm_wav_buffer(text, language=language, speech_rate=speech_rate)
        self.emitted_buffers.append(wav)
        return (wav, 16_000)

    def close(self) -> None:
        self.closed = True


class _SpySpeechBackend:
    def __init__(
        self,
        *,
        transcribe_exc: Exception | None = None,
        synthesize_exc: Exception | None = None,
    ) -> None:
        self._delegate = FixtureSpeechBackend()
        self._transcribe_exc = transcribe_exc
        self._synthesize_exc = synthesize_exc
        self.seen_asr_bufs: list[bytearray] = []
        self.emitted_wav_bufs: list[bytearray] = []
        self.closed = False

    @property
    def asr_backend_kind(self) -> AsrBackendKind:
        return "parakeet_vi"

    @property
    def tts_backend_kind(self) -> TtsBackendKind:
        return "supertonic3"

    def transcribe(
        self,
        request: InferSpeechTranscribeRequest,
        *,
        audio_buf: bytearray,
    ) -> SpeechTranscribeResult:
        self.seen_asr_bufs.append(audio_buf)
        assert any(byte != 0 for byte in audio_buf)
        if self._transcribe_exc is not None:
            raise self._transcribe_exc
        res = self._delegate.transcribe(request, audio_buf=audio_buf)
        return SpeechTranscribeResult(
            text=res.text,
            language=res.language,
            backend_kind="parakeet_vi",
            model_version="parakeet-ctc-vi-test",
            duration_ms=res.duration_ms,
        )

    def synthesize(self, request: InferSpeechSynthesizeRequest) -> SpeechSynthesizeResult:
        if self._synthesize_exc is not None:
            raise self._synthesize_exc
        res = self._delegate.synthesize(request)
        self.emitted_wav_bufs.append(res.wav_bytes)
        return SpeechSynthesizeResult(
            wav_bytes=res.wav_bytes,
            sample_rate_hz=res.sample_rate_hz,
            backend_kind="supertonic3",
            model_version="supertonic3-test",
        )

    def close(self) -> None:
        self.closed = True


def test_speech_request_models_enforce_strict_validation() -> None:
    with pytest.raises(ValidationError):
        InferSpeechTranscribeRequest(audio_b64="   ", language="vi")

    with pytest.raises(ValidationError):
        InferSpeechTranscribeRequest(audio_b64="AAAA", language="vi", extra_field="no")  # type: ignore[call-arg]

    with pytest.raises(ValidationError):
        InferSpeechSynthesizeRequest(text="   ", language="vi")

    with pytest.raises(ValidationError):
        InferSpeechSynthesizeRequest(text="a" * 601, language="vi")

    with pytest.raises(ValidationError):
        InferSpeechSynthesizeRequest(text="xin chào", language="vi", speech_rate=0.4)

    with pytest.raises(ValidationError):
        InferSpeechSynthesizeRequest(text="xin chào", language="vi", speech_rate=1.6)

    with pytest.raises(ValidationError):
        InferSpeechSynthesizeRequest(text="xin chào", language="vi", speech_rate=float("nan"))


@pytest.mark.parametrize("lang", ALL_LANGUAGES)
def test_fixture_speech_backend_transcribes_and_synthesizes_valid_riff_wave(
    lang: LanguageCode,
) -> None:
    backend = FixtureSpeechBackend()
    raw_audio = bytearray(b"fake-spoken-pcm-audio-bytes-123456")

    asr_res = backend.transcribe(
        InferSpeechTranscribeRequest(
            audio_b64=base64.b64encode(raw_audio).decode("ascii"),
            language=lang,
        ),
        audio_buf=raw_audio,
    )
    assert asr_res.text.strip() != ""
    assert asr_res.language == lang
    assert asr_res.backend_kind == "fixture"
    assert asr_res.duration_ms > 0

    tts_res = backend.synthesize(
        InferSpeechSynthesizeRequest(text="Xin chào Wordway", language=lang, speech_rate=1.1)
    )
    assert tts_res.backend_kind == "fixture"
    assert tts_res.wav_bytes[:4] == b"RIFF"
    assert tts_res.wav_bytes[8:12] == b"WAVE"
    with wave.open(io.BytesIO(bytes(tts_res.wav_bytes)), "rb") as wav_reader:
        assert wav_reader.getnchannels() == 1
        assert wav_reader.getsampwidth() == 2
        assert wav_reader.getframerate() == tts_res.sample_rate_hz
        assert wav_reader.getnframes() > 0


@pytest.mark.parametrize("asr_kind", ["parakeet_vi", "zipformer_vi"])
def test_onnx_vietnamese_asr_backends_accept_vi_and_reject_non_vi_with_422(
    tmp_path: Path,
    asr_kind: OnnxAsrBackendKind,
) -> None:
    model_dir = tmp_path / asr_kind
    model_dir.mkdir()
    created_sessions: list[_StubAsrSession] = []

    def _factory(kind: OnnxAsrBackendKind, path: Path) -> _StubAsrSession:
        assert kind == asr_kind
        assert path == model_dir
        sess = _StubAsrSession(kind)
        created_sessions.append(sess)
        return sess

    backend = OnnxAsrBackend(
        backend_kind=asr_kind,
        model_dir=model_dir,
        session_factory=_factory,
    )
    audio_buf = bytearray(b"PCM-VI-SPEECH-PAYLOAD-123456")
    audio_b64 = base64.b64encode(audio_buf).decode("ascii")

    vi_out = backend.transcribe(
        InferSpeechTranscribeRequest(audio_b64=audio_b64, language="vi"),
        audio_buf=audio_buf,
    )
    assert vi_out.backend_kind == asr_kind
    assert vi_out.language == "vi"
    assert vi_out.text == f"{asr_kind}:vi:transcript"
    assert vi_out.duration_ms == 420

    other_langs: tuple[LanguageCode, ...] = ("en", "ja", "ko", "zh", "fr")
    for other_lang in other_langs:
        with pytest.raises(WorkerDomainError) as exc_info:
            backend.transcribe(
                InferSpeechTranscribeRequest(
                    audio_b64=audio_b64,
                    language=other_lang,
                ),
                audio_buf=audio_buf,
            )
        assert exc_info.value.status_code == 422
        assert exc_info.value.code == "LANGUAGE_NOT_CALIBRATED"

    backend.close()
    assert len(created_sessions) == 1
    assert created_sessions[0].closed is True


def test_onnx_whisper_base_accepts_all_six_languages(tmp_path: Path) -> None:
    model_dir = tmp_path / "whisper-base"
    model_dir.mkdir()
    backend = OnnxAsrBackend(
        backend_kind="whisper_base",
        model_dir=model_dir,
        session_factory=lambda kind, _path: _StubAsrSession(kind),
    )
    audio_buf = bytearray(b"PCM-MULTI-SPEECH-PAYLOAD")
    audio_b64 = base64.b64encode(audio_buf).decode("ascii")

    for lang in ALL_LANGUAGES:
        res = backend.transcribe(
            InferSpeechTranscribeRequest(audio_b64=audio_b64, language=lang),
            audio_buf=audio_buf,
        )
        assert res.backend_kind == "whisper_base"
        assert res.language == lang
        assert res.text == f"whisper_base:{lang}:transcript"
    backend.close()


def test_onnx_tts_backends_enforce_supertonic3_and_vieneu_nano_language_matrix(
    tmp_path: Path,
) -> None:
    supertonic_dir = tmp_path / "supertonic3"
    supertonic_dir.mkdir()
    vieneu_dir = tmp_path / "vieneu_nano"
    vieneu_dir.mkdir()

    supertonic = OnnxTtsBackend(
        backend_kind="supertonic3",
        model_dir=supertonic_dir,
        session_factory=lambda kind, _path: _StubTtsSession(kind),
    )
    supertonic_langs: tuple[LanguageCode, ...] = ("vi", "en", "ja", "ko", "fr")
    for lang in supertonic_langs:
        res = supertonic.synthesize(
            InferSpeechSynthesizeRequest(text="Hello Wordway", language=lang)
        )
        assert res.backend_kind == "supertonic3"
        assert res.wav_bytes[:4] == b"RIFF"

    with pytest.raises(WorkerDomainError) as zh_exc:
        supertonic.synthesize(InferSpeechSynthesizeRequest(text="你好", language="zh"))
    assert zh_exc.value.status_code == 422
    assert zh_exc.value.code == "LANGUAGE_NOT_CALIBRATED"
    assert "supertonic3" in zh_exc.value.message
    assert "zh" in zh_exc.value.message

    fixture_tts = FixtureSpeechBackend()
    zh_fixture = fixture_tts.synthesize(InferSpeechSynthesizeRequest(text="你好", language="zh"))
    assert zh_fixture.backend_kind == "fixture"
    assert zh_fixture.wav_bytes[:4] == b"RIFF"

    with pytest.raises(WorkerDomainError) as fixture_zh_exc:
        fixture_tts.synthesize(
            InferSpeechSynthesizeRequest(text="你好", language="zh", tts_backend="supertonic3")
        )
    assert fixture_zh_exc.value.status_code == 422
    assert fixture_zh_exc.value.code == "LANGUAGE_NOT_CALIBRATED"

    vieneu = OnnxTtsBackend(
        backend_kind="vieneu_nano",
        model_dir=vieneu_dir,
        session_factory=lambda kind, _path: _StubTtsSession(kind),
    )
    allowed_langs: tuple[LanguageCode, ...] = ("vi", "en")
    for allowed_lang in allowed_langs:
        res = vieneu.synthesize(
            InferSpeechSynthesizeRequest(
                text="Xin chào",
                language=allowed_lang,
            )
        )
        assert res.backend_kind == "vieneu_nano"
        assert res.wav_bytes[:4] == b"RIFF"

    blocked_langs: tuple[LanguageCode, ...] = ("ja", "ko", "zh", "fr")
    for blocked_lang in blocked_langs:
        with pytest.raises(WorkerDomainError) as exc_info:
            vieneu.synthesize(
                InferSpeechSynthesizeRequest(
                    text="こんにちは",
                    language=blocked_lang,
                )
            )
        assert exc_info.value.status_code == 422
        assert exc_info.value.code == "LANGUAGE_NOT_CALIBRATED"

    supertonic.close()
    vieneu.close()


def test_build_speech_backend_from_env_enforces_production_fail_fast(tmp_path: Path) -> None:
    # Dev defaults cleanly to FixtureSpeechBackend.
    dev_backend = build_speech_backend_from_env({"WORDWAY_ENV": "development"})
    assert dev_backend.asr_backend_kind == "fixture"
    assert dev_backend.tts_backend_kind == "fixture"

    # Production rejects fixture ASR and fixture TTS.
    with pytest.raises(WorkerStartupError, match="WORDWAY_ASR_BACKEND"):
        build_speech_backend_from_env(
            {"WORDWAY_ENV": "production", "WORDWAY_ASR_BACKEND": "fixture"}
        )

    with pytest.raises(WorkerStartupError, match="WORDWAY_TTS_BACKEND"):
        build_speech_backend_from_env(
            {"WORDWAY_ENV": "production", "WORDWAY_TTS_BACKEND": "fixture"}
        )

    # Production rejects missing ONNX model directory.
    missing_dir = tmp_path / "does-not-exist"
    with pytest.raises(WorkerStartupError, match="WORDWAY_ASR_MODEL_DIR"):
        build_speech_backend_from_env(
            {
                "WORDWAY_ENV": "production",
                "WORDWAY_ASR_BACKEND": "parakeet_vi",
                "WORDWAY_ASR_MODEL_DIR": str(missing_dir),
                "WORDWAY_TTS_BACKEND": "supertonic3",
                "WORDWAY_TTS_MODEL_DIR": str(tmp_path),
            }
        )

    with pytest.raises(WorkerStartupError, match="WORDWAY_TTS_MODEL_DIR"):
        build_speech_backend_from_env(
            {
                "WORDWAY_ENV": "production",
                "WORDWAY_ASR_BACKEND": "whisper_base",
                "WORDWAY_ASR_MODEL_DIR": str(tmp_path),
                "WORDWAY_TTS_BACKEND": "supertonic3",
                "WORDWAY_TTS_MODEL_DIR": str(missing_dir),
            }
        )

    # Production succeeds with existing ONNX model directories.
    asr_dir = tmp_path / "asr"
    tts_dir = tmp_path / "tts"
    asr_dir.mkdir()
    tts_dir.mkdir()
    prod_backend = build_speech_backend_from_env(
        {
            "WORDWAY_ENV": "production",
            "WORDWAY_ASR_BACKEND": "parakeet_vi",
            "WORDWAY_ASR_MODEL_DIR": str(asr_dir),
            "WORDWAY_TTS_BACKEND": "supertonic3",
            "WORDWAY_TTS_MODEL_DIR": str(tts_dir),
        },
        asr_session_factory=lambda kind, _p: _StubAsrSession(kind),
        tts_session_factory=lambda kind, _p: _StubTtsSession(kind),
    )
    assert isinstance(prod_backend, CompositeSpeechBackend)
    assert prod_backend.asr_backend_kind == "parakeet_vi"
    assert prod_backend.tts_backend_kind == "supertonic3"
    prod_backend.close()

    # Worker creation in production also fails fast if fixture speech is explicitly configured.
    with pytest.raises(WorkerStartupError):
        create_worker_from_env(
            {
                "WORDWAY_ENV": "production",
                "WORDWAY_INFERENCE_BACKEND": "vllm",
                "WORDWAY_VLLM_BASE_URL": "http://vllm.internal:8000",
                "WORDWAY_ASR_BACKEND": "fixture",
            }
        )

    # StatelessInferenceWorker rejects FixtureSpeechBackend when config.is_production=True.
    with pytest.raises(WorkerStartupError):
        StatelessInferenceWorker(
            config=WorkerConfig(
                queue_name="wordway-prod",
                is_production=True,
                backend_kind="vllm",
            ),
            speech_backend=FixtureSpeechBackend(),
        )


def test_asgi_speech_routes_zero_ephemeral_buffers_on_success_and_error() -> None:
    audio_b64 = base64.b64encode(b"SECRET-LEARNER-SPOKEN-VOICE-999999").decode("ascii")

    ok_spy = _SpySpeechBackend()
    with TestClient(
        create_inference_app(StatelessInferenceWorker(speech_backend=ok_spy))
    ) as client:
        asr_res = client.post(
            "/internal/v1/speech/transcribe",
            json={"audio_b64": audio_b64, "language": "vi"},
        )
        assert asr_res.status_code == 200
        asr_body = asr_res.json()
        assert asr_body["language"] == "vi"
        assert asr_body["backend_kind"] == "parakeet_vi"
        assert asr_body["model_version"] == "parakeet-ctc-vi-test"
        assert asr_body["duration_ms"] > 0

        tts_res = client.post(
            "/internal/v1/speech/synthesize",
            json={"text": "Xin chào", "language": "vi", "speech_rate": 1.0},
        )
        assert tts_res.status_code == 200
        tts_body = tts_res.json()
        assert tts_body["content_type"] == "audio/wav"
        assert tts_body["backend_kind"] == "supertonic3"
        decoded_wav = base64.b64decode(tts_body["audio_b64"])
        assert decoded_wav[:4] == b"RIFF"
        assert decoded_wav[8:12] == b"WAVE"

    assert ok_spy.closed is True
    assert len(ok_spy.seen_asr_bufs) == 1
    assert all(byte == 0 for byte in ok_spy.seen_asr_bufs[0])
    assert len(ok_spy.emitted_wav_bufs) == 1
    assert all(byte == 0 for byte in ok_spy.emitted_wav_bufs[0])

    # Incoming ASR buffer is still zeroed when backend raises an unexpected exception.
    crash_spy = _SpySpeechBackend(transcribe_exc=RuntimeError("onnx-runtime-oom"))
    with TestClient(
        create_inference_app(StatelessInferenceWorker(speech_backend=crash_spy)),
        raise_server_exceptions=False,
    ) as client:
        crash_res = client.post(
            "/internal/v1/speech/transcribe",
            json={"audio_b64": audio_b64, "language": "vi"},
        )
    assert crash_res.status_code == 500
    assert audio_b64 not in crash_res.text
    assert len(crash_spy.seen_asr_bufs) == 1
    assert all(byte == 0 for byte in crash_spy.seen_asr_bufs[0])
    assert crash_spy.closed is True


def test_asgi_speech_routes_enforce_body_size_cap_and_sanitized_400_errors() -> None:
    secret_audio = base64.b64encode(b"ULTRA-SECRET-VOICE-CLIP-1234567890").decode("ascii")
    app = create_inference_app(StatelessInferenceWorker(), max_request_bytes=1024)

    with TestClient(app) as client:
        # 413 body limit enforced before JSON parsing on /internal/v1/speech/transcribe.
        huge_body = ('{"audio_b64":"' + ("A" * 2048) + '","language":"vi"}').encode("utf-8")
        too_large = client.post(
            "/internal/v1/speech/transcribe",
            content=huge_body,
            headers={"Content-Type": "application/json"},
        )
        assert too_large.status_code == 413
        assert too_large.json()["code"] == "PAYLOAD_TOO_LARGE"

        # Invalid payload returns sanitized 400 without echoing audio_b64.
        bad_asr = client.post(
            "/internal/v1/speech/transcribe",
            json={"audio_b64": secret_audio, "language": "bad-lang", "extra_key": "nope"},
        )
        assert bad_asr.status_code == 400
        assert bad_asr.json()["code"] == "BAD_REQUEST"
        assert secret_audio not in bad_asr.text
        assert "nope" not in bad_asr.text

        bad_tts = client.post(
            "/internal/v1/speech/synthesize",
            json={"text": "x" * 601, "language": "vi"},
        )
        assert bad_tts.status_code == 400
        assert bad_tts.json()["code"] == "BAD_REQUEST"
        assert "xxxx" not in bad_tts.text


@dataclass(frozen=True)
class _FakeOrtInputMeta:
    name: str
    type: str


def test_onnx_runtime_tts_session_invokes_real_session_run_and_encodes_returned_pcm(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    model_dir = tmp_path / "supertonic3"
    weights_dir = model_dir / "weights"
    weights_dir.mkdir(parents=True)
    model_file = weights_dir / "acoustic.onnx"
    model_file.write_bytes(b"fake-onnx-model")
    (model_dir / "manifest.json").write_text(
        json.dumps(
            {
                "pack_id": "tts-supertonic3-multilang-v1",
                "onnx_files": ["weights/acoustic.onnx"],
                "sample_rate_hz": 24_000,
                "entry_model": "weights/acoustic.onnx",
            }
        ),
        encoding="utf-8",
    )

    recorded_runs: list[dict[str, Any]] = []
    expected_pcm = [0.25, -0.5, 0.75, -0.25, 0.0, 0.5]
    fail_next_run = False

    class _FakeInferenceSession:
        def __init__(self, path: str, providers: list[str]) -> None:
            assert Path(path).resolve() == model_file.resolve()
            assert providers == ["CPUExecutionProvider"]

        def get_inputs(self) -> list[_FakeOrtInputMeta]:
            return [
                _FakeOrtInputMeta(name="input_ids", type="tensor(int64)"),
                _FakeOrtInputMeta(name="speech_rate", type="tensor(float)"),
                _FakeOrtInputMeta(name="language", type="tensor(string)"),
                _FakeOrtInputMeta(name="voice_id", type="tensor(string)"),
            ]

        def run(self, output_names: Any, feed_dict: dict[str, Any]) -> list[Any]:
            assert output_names is None
            recorded_runs.append(feed_dict)
            if fail_next_run:
                raise RuntimeError("ORT runtime execution crash")
            return [[expected_pcm]]

    fake_ort = types.SimpleNamespace(InferenceSession=_FakeInferenceSession)
    monkeypatch.setitem(sys.modules, "onnxruntime", fake_ort)

    session = _OnnxRuntimeTtsSession("supertonic3", model_dir)
    wav_buf, sample_rate = session.synthesize(
        "Xin chào",
        language="vi",
        speech_rate=1.25,
        voice_id="vi-female-1",
    )
    assert sample_rate == 24_000
    assert len(recorded_runs) == 1
    feed = recorded_runs[0]
    assert list(feed["input_ids"][0]) == [ord(ch) for ch in "Xin chào"]
    assert pytest.approx(float(feed["speech_rate"][0]), rel=1e-5) == 1.25
    assert list(feed["language"]) == ["vi"]
    assert list(feed["voice_id"]) == ["vi-female-1"]

    with wave.open(io.BytesIO(bytes(wav_buf)), "rb") as reader:
        assert reader.getnchannels() == 1
        assert reader.getsampwidth() == 2
        assert reader.getframerate() == 24_000
        assert reader.getnframes() == len(expected_pcm)
        raw_frames = reader.readframes(len(expected_pcm))
        decoded_int16 = struct.unpack(f"<{len(expected_pcm)}h", raw_frames)
        expected_int16 = tuple(round(s * 32_767.0) for s in expected_pcm)
        assert decoded_int16 == expected_int16

    # Runtime failure raises 503 SERVICE_UNAVAILABLE — never silently returns a fake sine wave.
    fail_next_run = True
    with pytest.raises(WorkerDomainError) as exc_info:
        session.synthesize(
            "Xin chào",
            language="vi",
            speech_rate=1.0,
            voice_id=None,
        )
    assert exc_info.value.status_code == 503
    assert exc_info.value.code == "SERVICE_UNAVAILABLE"

    # encode_pcm_samples_to_wav rejects empty outputs fail-closed.
    with pytest.raises(ValueError):
        encode_pcm_samples_to_wav([])

    session.close()


def test_sherpa_onnx_whisper_asr_session_passes_language_per_recognizer(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    model_dir = tmp_path / "whisper-base"
    model_dir.mkdir()
    (model_dir / "tokens.txt").write_text("a 1\n", encoding="utf-8")
    (model_dir / "whisper-encoder.onnx").write_bytes(b"enc")
    (model_dir / "whisper-decoder.onnx").write_bytes(b"dec")

    created_languages: list[str] = []

    class _FakeStream:
        def __init__(self, lang: str) -> None:
            self.result = types.SimpleNamespace(text=f"decoded-{lang}")

        def accept_waveform(self, sample_rate: int, samples: list[float]) -> None:
            assert sample_rate == 16_000
            assert len(samples) > 0

    class _FakeRecognizer:
        def __init__(self, lang: str) -> None:
            self._lang = lang

        def create_stream(self) -> _FakeStream:
            return _FakeStream(self._lang)

        def decode_stream(self, stream: _FakeStream) -> None:
            assert isinstance(stream, _FakeStream)

    class _FakeOfflineRecognizerFactory:
        @staticmethod
        def from_whisper(
            *,
            encoder: str,
            decoder: str,
            tokens: str,
            language: str,
        ) -> _FakeRecognizer:
            assert encoder.endswith("whisper-encoder.onnx")
            assert decoder.endswith("whisper-decoder.onnx")
            assert tokens.endswith("tokens.txt")
            created_languages.append(language)
            return _FakeRecognizer(language)

    fake_sherpa = types.SimpleNamespace(OfflineRecognizer=_FakeOfflineRecognizerFactory)
    monkeypatch.setitem(sys.modules, "sherpa_onnx", fake_sherpa)

    session = _SherpaOnnxAsrSession("whisper_base", model_dir)
    pcm = bytearray(struct.pack("<160h", *([1000] * 160)))
    ja_text, _ = session.transcribe(pcm, language="ja")
    vi_text, _ = session.transcribe(pcm, language="vi")
    ja_cached_text, _ = session.transcribe(pcm, language="ja")

    assert ja_text == "decoded-ja"
    assert vi_text == "decoded-vi"
    assert ja_cached_text == "decoded-ja"
    assert created_languages == ["ja", "vi"]
    session.close()


def test_sherpa_onnx_whisper_resolves_base_tokens_and_fails_closed_when_missing(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    model_dir = tmp_path / "sherpa-onnx-whisper-base"
    model_dir.mkdir()
    (model_dir / "base-tokens.txt").write_text("a 1\n", encoding="utf-8")
    (model_dir / "base-encoder.int8.onnx").write_bytes(b"enc")
    (model_dir / "base-decoder.int8.onnx").write_bytes(b"dec")

    seen_tokens_paths: list[str] = []

    class _FakeStream:
        def __init__(self) -> None:
            self.result = types.SimpleNamespace(text="bonjour")

        def accept_waveform(self, sample_rate: int, samples: list[float]) -> None:
            assert sample_rate == 16_000
            assert len(samples) > 0

    class _FakeRecognizer:
        def create_stream(self) -> _FakeStream:
            return _FakeStream()

        def decode_stream(self, stream: _FakeStream) -> None:
            assert isinstance(stream, _FakeStream)

    class _FakeFactory:
        @staticmethod
        def from_whisper(
            *,
            encoder: str,
            decoder: str,
            tokens: str,
            language: str,
        ) -> _FakeRecognizer:
            assert encoder.endswith("base-encoder.int8.onnx")
            assert decoder.endswith("base-decoder.int8.onnx")
            assert language == "fr"
            seen_tokens_paths.append(tokens)
            return _FakeRecognizer()

    monkeypatch.setitem(
        sys.modules,
        "sherpa_onnx",
        types.SimpleNamespace(OfflineRecognizer=_FakeFactory),
    )

    session = _SherpaOnnxAsrSession("whisper_base", model_dir)
    pcm = bytearray(struct.pack("<160h", *([1000] * 160)))
    text, duration_ms = session.transcribe(pcm, language="fr")
    assert text == "bonjour"
    assert duration_ms > 0
    assert seen_tokens_paths == [str(model_dir / "base-tokens.txt")]
    session.close()

    empty_dir = tmp_path / "whisper-missing-tokens"
    empty_dir.mkdir()
    (empty_dir / "base-encoder.int8.onnx").write_bytes(b"enc")
    (empty_dir / "base-decoder.int8.onnx").write_bytes(b"dec")
    with pytest.raises(WorkerDomainError) as missing_exc:
        _SherpaOnnxAsrSession("whisper_base", empty_dir)
    assert missing_exc.value.status_code == 503
    assert missing_exc.value.code == "SERVICE_UNAVAILABLE"
    assert "base-tokens.txt" in missing_exc.value.message
