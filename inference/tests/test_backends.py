from __future__ import annotations

import base64
import json

import httpx
import pytest

from wordway_inference.backends import (
    FixtureInferenceBackend,
    GeminiApiBackend,
    InferAskRequest,
    InferPronunciationRequest,
    OpenAICompatibleBackend,
    WorkerDomainError,
    WorkerStartupError,
    build_backend_from_env,
)
from wordway_inference.contracts import ContractValidator


def test_build_backend_defaults_to_fixture_in_non_production() -> None:
    backend = build_backend_from_env({})
    assert isinstance(backend, FixtureInferenceBackend)
    assert backend.backend_kind == "fixture"


@pytest.mark.parametrize("env_key", ["WORDWAY_ENV", "NODE_ENV"])
@pytest.mark.parametrize("backend_val", ["", "fixture", "FIXTURE"])
def test_production_startup_refuses_fixture_or_unset_backend(
    env_key: str,
    backend_val: str,
) -> None:
    env = {env_key: "production"}
    if backend_val:
        env["WORDWAY_INFERENCE_BACKEND"] = backend_val

    with pytest.raises(WorkerStartupError, match="fixture|production"):
        build_backend_from_env(env)


@pytest.mark.parametrize(
    ("backend_kind", "missing_var"),
    [
        ("vllm", "WORDWAY_VLLM_BASE_URL"),
        ("openai_compat", "WORDWAY_OPENAI_API_KEY"),
        ("gemini", "WORDWAY_GEMINI_API_KEY"),
    ],
)
def test_production_startup_refuses_missing_required_backend_env(
    backend_kind: str,
    missing_var: str,
) -> None:
    env = {
        "WORDWAY_ENV": "production",
        "WORDWAY_INFERENCE_BACKEND": backend_kind,
    }
    with pytest.raises(WorkerStartupError, match=missing_var):
        build_backend_from_env(env)


def test_build_backend_accepts_valid_production_configs() -> None:
    vllm = build_backend_from_env(
        {
            "WORDWAY_ENV": "production",
            "WORDWAY_INFERENCE_BACKEND": "vllm",
            "WORDWAY_VLLM_BASE_URL": "http://vllm-gemma4.internal:8000",
            "WORDWAY_MODEL_VERSION": "google/gemma-4-e4b-it",
        }
    )
    assert isinstance(vllm, OpenAICompatibleBackend)
    assert vllm.backend_kind == "vllm"

    openai_compat = build_backend_from_env(
        {
            "NODE_ENV": "production",
            "WORDWAY_INFERENCE_BACKEND": "openai_compat",
            "WORDWAY_OPENAI_API_KEY": "sk-test-valid",
        }
    )
    assert isinstance(openai_compat, OpenAICompatibleBackend)
    assert openai_compat.backend_kind == "openai_compat"

    gemini = build_backend_from_env(
        {
            "WORDWAY_ENV": "production",
            "WORDWAY_INFERENCE_BACKEND": "gemini",
            "WORDWAY_GEMINI_API_KEY": "AIza-test-valid",
        }
    )
    assert isinstance(gemini, GeminiApiBackend)
    assert gemini.backend_kind == "gemini"


def test_openai_compat_vllm_ask_sends_multimodal_photo_and_parses_canonical_response() -> None:
    captured_requests: list[tuple[str, dict[str, str], dict[str, object]]] = []

    def handler(req: httpx.Request) -> httpx.Response:
        body = json.loads(req.content.decode("utf-8"))
        captured_requests.append((str(req.url), dict(req.headers), body))
        model_json = {
            "response": {
                "confidence": 0.91,
                "is_low_confidence": False,
                "segments": [
                    {"seq": 0, "lang": "vi", "text": "Trong ảnh là món"},
                    {"seq": 1, "lang": "ja", "text": "抹茶"},
                    {"seq": 2, "lang": "vi", "text": "nghĩa là trà xanh matcha."},
                ],
                "follow_up_suggestion": "Bạn muốn học cách gọi đồ uống này không?",
            },
            "card_candidates": [
                {
                    "term": "抹茶",
                    "canonical_term": "抹茶",
                    "part_of_speech": "noun",
                    "sense": "trà xanh matcha",
                    "phonetic": "matcha",
                    "example": {
                        "target": "冷たい抹茶をください。",
                        "native": "Cho tôi một ly matcha lạnh nhé.",
                    },
                    "topic": "Cafe",
                    "difficulty": "A2",
                    "confidence": 0.91,
                }
            ],
        }
        return httpx.Response(
            200,
            json={
                "id": "chatcmpl-1",
                "choices": [{"message": {"role": "assistant", "content": json.dumps(model_json)}}],
                "usage": {"prompt_tokens": 320, "completion_tokens": 110},
            },
        )

    backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm-gemma4.internal:8000",
        api_key="vllm-internal-key",
        model="google/gemma-4-e4b-it",
        transport=httpx.MockTransport(handler),
    )

    jpeg_bytes = bytearray(b"\xff\xd8\xff\xe0FAKE-JPEG-BYTES")
    request = InferAskRequest(
        ask_id="ask-vllm-01",
        native_language="vi",
        target_language="ja",
        level="A2",
        question_text="Món này tiếng Nhật là gì?",
        battery_saver=True,
    )

    result = backend.infer_ask(request, photo_buf=jpeg_bytes, audio_buf=None)

    assert len(captured_requests) == 1
    url, headers, sent = captured_requests[0]
    assert url == "http://vllm-gemma4.internal:8000/v1/chat/completions"
    assert headers["authorization"] == "Bearer vllm-internal-key"
    assert sent["model"] == "google/gemma-4-e4b-it"
    assert sent["response_format"] == {"type": "json_object"}

    messages = sent["messages"]
    assert isinstance(messages, list)
    user_parts = messages[-1]["content"]
    image_parts = [p for p in user_parts if isinstance(p, dict) and p.get("type") == "image_url"]
    assert len(image_parts) == 1
    expected_b64 = base64.b64encode(bytes(jpeg_bytes)).decode("ascii")
    assert image_parts[0]["image_url"]["url"] == f"data:image/jpeg;base64,{expected_b64}"
    assert image_parts[0]["image_url"]["detail"] == "low"

    validator = ContractValidator()
    assert validator.validate_json_schema("response", result.response_payload) == []
    resp = validator.parse_response(result.response_payload)
    assert resp.processing_mode == "CLOUD"
    assert resp.model_version == "google/gemma-4-e4b-it"
    assert len(result.card_candidate_payloads) == 1
    assert validator.validate_json_schema("card-candidate", result.card_candidate_payloads[0]) == []
    cand = validator.parse_card_candidate(result.card_candidate_payloads[0])
    assert cand.term == "抹茶"
    assert cand.target_language == "ja"
    assert result.estimated_cost_usd > 0


def test_openai_compat_repairs_malformed_json_with_bounded_retry() -> None:
    calls = 0

    def handler(_req: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        if calls == 1:
            return httpx.Response(
                200,
                json={"choices": [{"message": {"content": "{broken json"}}]},
            )
        fenced = """Here is the JSON:
```json
{
  "response": {
    "confidence": 0.88,
    "is_low_confidence": false,
    "segments": [
      {"seq": 0, "lang": "vi", "text": "Từ này là"},
      {"seq": 1, "lang": "en", "text": "Espresso"},
    ],
  },
  "card_candidates": [
    {
      "term": "Espresso",
      "canonical_term": "  Espresso ",
      "part_of_speech": "noun",
      "sense": "cà phê espresso",
      "phonetic": "/ɛˈsprɛsoʊ/",
      "example": {"target": "One espresso, please.", "native": "Cho tôi một ly espresso."},
      "topic": "Cafe",
      "difficulty": "A2",
    }
  ]
}
```"""
        return httpx.Response(
            200,
            json={"choices": [{"message": {"content": fenced}}]},
        )

    backend = OpenAICompatibleBackend(
        backend_kind="openai_compat",
        base_url="https://api.openai.com/v1",
        api_key="sk-test",
        model="gpt-4o-mini",
        max_repair_attempts=1,
        transport=httpx.MockTransport(handler),
    )

    out = backend.infer_ask(
        InferAskRequest(
            ask_id="ask-retry-01",
            native_language="vi",
            target_language="en",
            level="A2",
            question_text="Cái này là gì?",
        ),
        photo_buf=None,
        audio_buf=None,
    )

    assert calls == 2
    validator = ContractValidator()
    assert validator.validate_json_schema("response", out.response_payload) == []
    assert validator.validate_json_schema("card-candidate", out.card_candidate_payloads[0]) == []
    assert out.card_candidate_payloads[0]["canonical_term"] == "espresso"


def test_openai_compat_maps_timeout_to_504_worker_error() -> None:
    def handler(req: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("upstream timed out", request=req)

    backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        transport=httpx.MockTransport(handler),
    )

    with pytest.raises(WorkerDomainError) as exc_info:
        backend.infer_ask(
            InferAskRequest(
                ask_id="ask-timeout",
                native_language="vi",
                target_language="en",
                level="A1",
                question_text="What is this?",
            ),
            photo_buf=None,
            audio_buf=None,
        )

    assert exc_info.value.status_code == 504
    assert exc_info.value.code == "INFERENCE_TIMEOUT"


def test_openai_compat_pronunciation_sends_audio_and_returns_calibrated_pam_payload() -> None:
    captured_body: dict[str, object] = {}

    def handler(req: httpx.Request) -> httpx.Response:
        nonlocal captured_body
        captured_body = json.loads(req.content.decode("utf-8"))
        pam_json = {
            "overall": 74.5,
            "band": "CLOSE",
            "confidence": 0.89,
            "words": [
                {
                    "text": "coffee",
                    "score": 74.5,
                    "phonemes": [
                        {"expected": "k", "heard": "k", "score": 92.0, "error": None},
                        {"expected": "ɔ", "heard": "o", "score": 61.0, "error": "substitution"},
                        {"expected": "f", "heard": "f", "score": 84.0},
                        {"expected": "i", "heard": "i", "score": 81.0},
                    ],
                }
            ],
        }
        return httpx.Response(
            200,
            json={"choices": [{"message": {"content": json.dumps(pam_json)}}]},
        )

    backend = OpenAICompatibleBackend(
        backend_kind="openai_compat",
        base_url="https://api.openai.com/v1",
        api_key="sk-test",
        model="gpt-4o-audio-preview",
        transport=httpx.MockTransport(handler),
    )

    wav_audio = bytearray(b"RIFF\x24\x00\x00\x00WAVEfmt-fake-pcm-data-123456")
    out = backend.infer_pronunciation(
        InferPronunciationRequest(
            reference_term="coffee",
            target_language="en",
            audio_b64=base64.b64encode(bytes(wav_audio)).decode("ascii"),
        ),
        audio_buf=wav_audio,
    )

    messages = captured_body["messages"]
    assert isinstance(messages, list)
    user_parts = messages[-1]["content"]
    audio_parts = [p for p in user_parts if isinstance(p, dict) and p.get("type") == "input_audio"]
    assert len(audio_parts) == 1
    assert audio_parts[0]["input_audio"]["format"] == "wav"

    validator = ContractValidator()
    assert validator.validate_json_schema("pronunciation-assessment", out.assessment_payload) == []
    parsed = validator.parse_pronunciation_assessment(out.assessment_payload)
    assert parsed.band == "CLOSE"
    assert parsed.words[0].phonemes[0].error is None
    assert parsed.words[0].phonemes[1].error == "substitution"


def test_gemini_backend_ask_sends_inline_media_and_response_schema() -> None:
    captured: list[tuple[str, dict[str, str], dict[str, object]]] = []

    def handler(req: httpx.Request) -> httpx.Response:
        body = json.loads(req.content.decode("utf-8"))
        captured.append((str(req.url), dict(req.headers), body))
        model_json = {
            "response": {
                "confidence": 0.95,
                "is_low_confidence": False,
                "segments": [
                    {"seq": 0, "lang": "vi", "text": "Món này trong tiếng Hàn là"},
                    {"seq": 1, "lang": "ko", "text": "김밥"},
                    {"seq": 2, "lang": "vi", "text": "(cơm cuộn rong biển)."},
                ],
            },
            "card_candidates": [
                {
                    "term": "김밥",
                    "canonical_term": "김밥",
                    "part_of_speech": "noun",
                    "sense": "cơm cuộn rong biển",
                    "phonetic": "gimbap",
                    "example": {
                        "target": "김밥 한 줄 주세요.",
                        "native": "Cho tôi một cuộn gimbap nhé.",
                    },
                    "topic": "Food",
                    "difficulty": "A1",
                }
            ],
        }
        return httpx.Response(
            200,
            json={
                "candidates": [
                    {"content": {"role": "model", "parts": [{"text": json.dumps(model_json)}]}}
                ],
                "usageMetadata": {"promptTokenCount": 400, "candidatesTokenCount": 120},
            },
        )

    backend = GeminiApiBackend(
        api_key="AIza-secret-key",
        model="gemini-2.5-flash",
        transport=httpx.MockTransport(handler),
    )

    webp_photo = bytearray(b"RIFF\x12\x00\x00\x00WEBPVP8-FAKE")
    wav_audio = bytearray(b"RIFF\x24\x00\x00\x00WAVEfmt-AUDIO-FAKE")
    out = backend.infer_ask(
        InferAskRequest(
            ask_id="ask-gemini-01",
            native_language="vi",
            target_language="ko",
            level="A1",
            question_text="Món này tiếng Hàn gọi là gì?",
        ),
        photo_buf=webp_photo,
        audio_buf=wav_audio,
    )

    assert len(captured) == 1
    url, headers, sent = captured[0]
    assert (
        url
        == "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
    )
    assert "AIza-secret-key" not in url
    assert headers["x-goog-api-key"] == "AIza-secret-key"

    gen_cfg = sent["generationConfig"]
    assert isinstance(gen_cfg, dict)
    assert gen_cfg["responseMimeType"] == "application/json"
    assert "responseSchema" in gen_cfg

    contents = sent["contents"]
    assert isinstance(contents, list)
    parts = contents[0]["parts"]
    inline_mimes = [p["inlineData"]["mimeType"] for p in parts if "inlineData" in p]
    assert inline_mimes == ["image/webp", "audio/wav"]

    validator = ContractValidator()
    assert validator.validate_json_schema("response", out.response_payload) == []
    assert validator.validate_json_schema("card-candidate", out.card_candidate_payloads[0]) == []
    assert out.card_candidate_payloads[0]["term"] == "김밥"
    assert out.estimated_cost_usd > 0


def test_gemini_backend_pronunciation_sends_inline_audio_and_schema() -> None:
    captured_body: dict[str, object] = {}

    def handler(req: httpx.Request) -> httpx.Response:
        nonlocal captured_body
        captured_body = json.loads(req.content.decode("utf-8"))
        pam_json = {
            "overall": 55.0,
            "band": "NEEDS_PRACTICE",
            "confidence": 0.87,
            "words": [
                {
                    "text": "street",
                    "score": 55.0,
                    "phonemes": [
                        {"expected": "s", "heard": "s", "score": 88.0},
                        {"expected": "t", "heard": None, "score": 15.0, "error": "omission"},
                        {"expected": "r", "heard": "r", "score": 78.0},
                    ],
                }
            ],
        }
        return httpx.Response(
            200,
            json={"candidates": [{"content": {"parts": [{"text": json.dumps(pam_json)}]}}]},
        )

    backend = GeminiApiBackend(
        api_key="AIza-secret-key",
        model="gemini-2.5-flash",
        transport=httpx.MockTransport(handler),
    )

    wav_audio = bytearray(b"RIFF\x24\x00\x00\x00WAVEfmt-STREET-AUDIO")
    out = backend.infer_pronunciation(
        InferPronunciationRequest(
            reference_term="street",
            target_language="en",
            audio_b64=base64.b64encode(bytes(wav_audio)).decode("ascii"),
        ),
        audio_buf=wav_audio,
    )

    gen_cfg = captured_body["generationConfig"]
    assert isinstance(gen_cfg, dict)
    assert gen_cfg["responseMimeType"] == "application/json"
    assert "responseSchema" in gen_cfg

    validator = ContractValidator()
    assert validator.validate_json_schema("pronunciation-assessment", out.assessment_payload) == []
    parsed = validator.parse_pronunciation_assessment(out.assessment_payload)
    assert parsed.band == "NEEDS_PRACTICE"
    assert parsed.words[0].phonemes[1].error == "omission"
    assert parsed.words[0].phonemes[1].heard is None


def test_gemini_backend_exhausted_repair_retry_raises_502_contract_violation() -> None:
    calls = 0

    def handler(_req: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        return httpx.Response(
            200,
            json={
                "candidates": [
                    {"content": {"parts": [{"text": json.dumps({"response": {"segments": []}})}]}}
                ]
            },
        )

    backend = GeminiApiBackend(
        api_key="AIza-secret-key",
        max_repair_attempts=1,
        transport=httpx.MockTransport(handler),
    )

    with pytest.raises(WorkerDomainError) as exc_info:
        backend.infer_ask(
            InferAskRequest(
                ask_id="ask-bad-schema",
                native_language="vi",
                target_language="fr",
                level="B1",
                question_text="Qu'est-ce que c'est?",
            ),
            photo_buf=None,
            audio_buf=None,
        )

    assert calls == 2
    assert exc_info.value.status_code == 502
    assert exc_info.value.code == "INFERENCE_CONTRACT_VIOLATION"
