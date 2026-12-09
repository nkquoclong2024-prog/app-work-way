from __future__ import annotations

import base64
import json
from typing import Any, get_args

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
    format_native_level,
    normalize_difficulty_token,
)
from wordway_inference.contracts import (
    Band,
    ContractValidator,
    Difficulty,
    LanguageCode,
    Level,
    PartOfSpeech,
    PhonemeErrorType,
    TargetLanguageCode,
)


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

    with pytest.raises(WorkerStartupError, match=r"fixture|production"):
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
    resp_schema = gen_cfg["responseSchema"]
    assert isinstance(resp_schema, dict)
    assert resp_schema["properties"]["response"]["properties"]["segments"]["items"]["properties"][
        "lang"
    ]["enum"] == list(get_args(LanguageCode))
    cand_props = resp_schema["properties"]["card_candidates"]["items"]["properties"]
    assert cand_props["part_of_speech"]["enum"] == list(get_args(PartOfSpeech))
    assert cand_props["difficulty"]["enum"] == list(get_args(Difficulty))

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
    pam_schema = gen_cfg["responseSchema"]
    assert isinstance(pam_schema, dict)
    assert pam_schema["properties"]["band"]["enum"] == list(get_args(Band))
    phoneme_props = pam_schema["properties"]["words"]["items"]["properties"]["phonemes"]["items"][
        "properties"
    ]
    assert phoneme_props["error"]["enum"] == list(get_args(PhonemeErrorType))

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


@pytest.mark.parametrize(
    "bad_url",
    [
        "",
        "   ",
        "file:///etc/passwd",
        "ftp://upstream.internal/v1",
        "javascript:alert(1)",
        "http://",
        "https://",
        "http://:8000",
        "https://api.example.com/v1?secret=1",
        "https://api.example.com/v1#frag",
    ],
)
def test_backends_reject_invalid_upstream_base_url_in_constructors_and_env(bad_url: str) -> None:
    with pytest.raises(WorkerStartupError, match=r"base_url|URL"):
        OpenAICompatibleBackend(
            backend_kind="openai_compat",
            base_url=bad_url,
            api_key="sk-test",
        )

    with pytest.raises(WorkerStartupError, match=r"base_url|URL"):
        GeminiApiBackend(
            api_key="AIza-test",
            base_url=bad_url,
        )

    if bad_url.strip():
        with pytest.raises(WorkerStartupError, match="WORDWAY_VLLM_BASE_URL"):
            build_backend_from_env(
                {
                    "WORDWAY_INFERENCE_BACKEND": "vllm",
                    "WORDWAY_VLLM_BASE_URL": bad_url,
                }
            )
        with pytest.raises(WorkerStartupError, match="WORDWAY_OPENAI_BASE_URL"):
            build_backend_from_env(
                {
                    "WORDWAY_INFERENCE_BACKEND": "openai_compat",
                    "WORDWAY_OPENAI_API_KEY": "sk-test",
                    "WORDWAY_OPENAI_BASE_URL": bad_url,
                }
            )
        with pytest.raises(WorkerStartupError, match="WORDWAY_GEMINI_BASE_URL"):
            build_backend_from_env(
                {
                    "WORDWAY_INFERENCE_BACKEND": "gemini",
                    "WORDWAY_GEMINI_API_KEY": "AIza-test",
                    "WORDWAY_GEMINI_BASE_URL": bad_url,
                }
            )


@pytest.mark.parametrize(
    "bad_model",
    [
        "",
        "   ",
        "../secret",
        "google/../../etc/passwd",
        "gemini-2.5-flash?key=leak",
        "gemini-2.5-flash#frag",
        "model with spaces",
        "/leading-slash",
        "trailing-slash/",
        "double//slash",
    ],
)
def test_backends_reject_unsafe_model_identifiers(bad_model: str) -> None:
    with pytest.raises(WorkerStartupError, match="model"):
        OpenAICompatibleBackend(
            backend_kind="openai_compat",
            base_url="https://api.openai.com/v1",
            api_key="sk-test",
            model=bad_model,
        )

    with pytest.raises(WorkerStartupError, match="model"):
        GeminiApiBackend(
            api_key="AIza-test",
            model=bad_model,
        )

    if bad_model.strip():
        with pytest.raises(WorkerStartupError, match="model"):
            build_backend_from_env(
                {
                    "WORDWAY_INFERENCE_BACKEND": "gemini",
                    "WORDWAY_GEMINI_API_KEY": "AIza-test",
                    "WORDWAY_GEMINI_MODEL": bad_model,
                }
            )


@pytest.mark.parametrize("bad_gemini_model", ["models/gemini-2.5-flash", "gemini:embedContent"])
def test_gemini_backend_rejects_path_and_method_separators_in_model_id(
    bad_gemini_model: str,
) -> None:
    with pytest.raises(WorkerStartupError, match="model"):
        GeminiApiBackend(api_key="AIza-test", model=bad_gemini_model)


@pytest.mark.parametrize("bad_timeout", ["not-a-float", "0", "-5", "inf", "-inf", "nan", "NaN"])
def test_startup_rejects_invalid_or_non_finite_timeout_env(bad_timeout: str) -> None:
    with pytest.raises(WorkerStartupError, match="WORDWAY_INFERENCE_TIMEOUT_SECONDS"):
        build_backend_from_env(
            {
                "WORDWAY_INFERENCE_BACKEND": "openai_compat",
                "WORDWAY_OPENAI_API_KEY": "sk-test",
                "WORDWAY_INFERENCE_TIMEOUT_SECONDS": bad_timeout,
            }
        )


@pytest.mark.parametrize("bad_timeout", [0.0, -1.0, float("inf"), float("-inf"), float("nan")])
def test_backend_constructors_reject_non_finite_or_non_positive_timeout(bad_timeout: float) -> None:
    with pytest.raises(WorkerStartupError, match="timeout"):
        OpenAICompatibleBackend(
            backend_kind="vllm",
            base_url="http://vllm.internal:8000",
            timeout_seconds=bad_timeout,
        )
    with pytest.raises(WorkerStartupError, match="timeout"):
        GeminiApiBackend(
            api_key="AIza-test",
            timeout_seconds=bad_timeout,
        )


@pytest.mark.parametrize(
    "mutated_payload",
    [
        {
            "response": {
                "confidence": 0.9,
                "is_low_confidence": False,
                "segments": [{"seq": 0, "lang": "vi", "text": None}],
            },
            "card_candidates": [],
        },
        {
            "response": {
                "confidence": 0.9,
                "is_low_confidence": False,
                "segments": [{"seq": 0, "lang": "vi", "text": "Từ phù hợp"}],
            },
            "card_candidates": [
                {
                    "term": None,
                    "canonical_term": "cup",
                    "part_of_speech": "noun",
                    "sense": "cái tách",
                    "phonetic": "/kʌp/",
                    "example": {"target": "A cup", "native": "Một cái tách"},
                    "topic": "Dining",
                    "difficulty": "A1",
                }
            ],
        },
        {
            "response": {
                "confidence": 0.9,
                "is_low_confidence": False,
                "segments": [{"seq": 0, "lang": "vi", "text": "Từ phù hợp"}],
            },
            "card_candidates": [
                {
                    "term": "cup",
                    "canonical_term": "cup",
                    "part_of_speech": "noun",
                    "sense": None,
                    "phonetic": "/kʌp/",
                    "example": {"target": "A cup", "native": "Một cái tách"},
                    "topic": "Dining",
                    "difficulty": "A1",
                }
            ],
        },
        {
            "response": {
                "confidence": 0.9,
                "is_low_confidence": False,
                "segments": [{"seq": 0, "lang": "vi", "text": "Từ phù hợp"}],
            },
            "card_candidates": [
                {
                    "term": "cup",
                    "canonical_term": "cup",
                    "part_of_speech": "noun",
                    "sense": "cái tách",
                    "phonetic": "/kʌp/",
                    "example": {"target": None, "native": "Một cái tách"},
                    "topic": "Dining",
                    "difficulty": "A1",
                }
            ],
        },
        {
            "response": {
                "confidence": 0.9,
                "is_low_confidence": False,
                "segments": [{"seq": 0, "lang": "vi", "text": "Từ phù hợp"}],
            },
            "card_candidates": [
                {
                    "term": "cup",
                    "canonical_term": "cup",
                    "part_of_speech": "noun",
                    "sense": "cái tách",
                    "phonetic": "/kʌp/",
                    "example": {"target": "A cup", "native": "Một cái tách"},
                    "topic": None,
                    "difficulty": "A1",
                }
            ],
        },
    ],
)
def test_ask_normalizer_rejects_json_null_fields_instead_of_coercing_to_none(
    mutated_payload: dict[str, object],
) -> None:
    def handler(_req: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={"choices": [{"message": {"content": json.dumps(mutated_payload)}}]},
        )

    backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        max_repair_attempts=0,
        transport=httpx.MockTransport(handler),
    )

    with pytest.raises(WorkerDomainError) as exc_info:
        backend.infer_ask(
            InferAskRequest(
                ask_id="ask-null-check",
                native_language="vi",
                target_language="en",
                level="A1",
                question_text="What is this?",
            ),
            photo_buf=None,
            audio_buf=None,
        )

    assert exc_info.value.status_code == 502
    assert exc_info.value.code == "INFERENCE_CONTRACT_VIOLATION"


def test_pronunciation_normalizer_rejects_json_null_word_text() -> None:
    pam_json = {
        "overall": 82.0,
        "band": "GOOD",
        "confidence": 0.9,
        "words": [
            {
                "text": None,
                "score": 82.0,
                "phonemes": [{"expected": "k", "heard": "k", "score": 90.0}],
            }
        ],
    }

    def handler(_req: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={"candidates": [{"content": {"parts": [{"text": json.dumps(pam_json)}]}}]},
        )

    backend = GeminiApiBackend(
        api_key="AIza-test",
        max_repair_attempts=0,
        transport=httpx.MockTransport(handler),
    )
    wav_audio = bytearray(b"RIFF\x24\x00\x00\x00WAVEfmt-fake-audio-123456")

    with pytest.raises(WorkerDomainError) as exc_info:
        backend.infer_pronunciation(
            InferPronunciationRequest(
                reference_term="cup",
                target_language="en",
                audio_b64=base64.b64encode(wav_audio).decode("ascii"),
            ),
            audio_buf=wav_audio,
        )

    assert exc_info.value.status_code == 502
    assert exc_info.value.code == "INFERENCE_CONTRACT_VIOLATION"


def test_backends_sanitize_502_contract_errors_without_leaking_model_values() -> None:
    secret_marker = "LEARNER-PRIVATE-TEXT-DO-NOT-ECHO"
    bad_json = {
        "response": {
            "confidence": 0.9,
            "is_low_confidence": False,
            "segments": [{"seq": 0, "lang": secret_marker, "text": secret_marker}],
        },
        "card_candidates": [],
    }

    openai_backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        max_repair_attempts=0,
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                json={"choices": [{"message": {"content": json.dumps(bad_json)}}]},
            )
        ),
    )
    with pytest.raises(WorkerDomainError) as openai_exc:
        openai_backend.infer_ask(
            InferAskRequest(ask_id="ask-leak-1", question_text="Hello"),
            photo_buf=None,
            audio_buf=None,
        )
    assert openai_exc.value.status_code == 502
    assert secret_marker not in openai_exc.value.message
    assert "segments" in openai_exc.value.message

    gemini_backend = GeminiApiBackend(
        api_key="AIza-test",
        max_repair_attempts=0,
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                json={"candidates": [{"content": {"parts": [{"text": json.dumps(bad_json)}]}}]},
            )
        ),
    )
    with pytest.raises(WorkerDomainError) as gemini_exc:
        gemini_backend.infer_ask(
            InferAskRequest(ask_id="ask-leak-2", question_text="Hello"),
            photo_buf=None,
            audio_buf=None,
        )
    assert gemini_exc.value.status_code == 502
    assert secret_marker not in gemini_exc.value.message
    assert "segments" in gemini_exc.value.message


@pytest.mark.parametrize(
    "bad_usage",
    [
        {"prompt_tokens": True, "completion_tokens": 100},
        {"prompt_tokens": 100, "completion_tokens": False},
        {"prompt_tokens": -50, "completion_tokens": 100},
        {"prompt_tokens": float("nan"), "completion_tokens": 100},
        {"prompt_tokens": float("inf"), "completion_tokens": 100},
    ],
)
def test_openai_and_gemini_cost_estimation_rejects_bool_negative_and_non_finite_tokens(
    bad_usage: dict[str, object],
) -> None:
    valid_model_json = {
        "response": {
            "confidence": 0.9,
            "is_low_confidence": False,
            "segments": [{"seq": 0, "lang": "vi", "text": "Từ phù hợp là cup."}],
        },
        "card_candidates": [],
    }
    openai_body = json.dumps(
        {
            "choices": [{"message": {"content": json.dumps(valid_model_json)}}],
            "usage": bad_usage,
        },
        allow_nan=True,
    ).encode("utf-8")
    openai_backend = OpenAICompatibleBackend(
        backend_kind="openai_compat",
        base_url="https://api.openai.com/v1",
        api_key="sk-test",
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                content=openai_body,
                headers={"Content-Type": "application/json"},
            )
        ),
    )
    openai_res = openai_backend.infer_ask(
        InferAskRequest(ask_id="ask-cost-1", question_text="What is this?"),
        photo_buf=None,
        audio_buf=None,
    )
    assert openai_res.estimated_cost_usd == 0.0020

    gemini_usage = {
        "promptTokenCount": bad_usage["prompt_tokens"],
        "candidatesTokenCount": bad_usage["completion_tokens"],
    }
    gemini_body = json.dumps(
        {
            "candidates": [{"content": {"parts": [{"text": json.dumps(valid_model_json)}]}}],
            "usageMetadata": gemini_usage,
        },
        allow_nan=True,
    ).encode("utf-8")
    gemini_backend = GeminiApiBackend(
        api_key="AIza-test",
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                content=gemini_body,
                headers={"Content-Type": "application/json"},
            )
        ),
    )
    gemini_res = gemini_backend.infer_ask(
        InferAskRequest(ask_id="ask-cost-2", question_text="What is this?"),
        photo_buf=None,
        audio_buf=None,
    )
    assert gemini_res.estimated_cost_usd == 0.0008


def test_repair_turns_omit_inline_media_for_openai_and_gemini() -> None:
    photo_raw = b"\xff\xd8\xff\xe0PHOTO-MEDIA-DO-NOT-RESEND"
    audio_raw = b"RIFF\x24\x00\x00\x00WAVEAUDIO-MEDIA-DO-NOT-RESEND"
    photo_b64 = base64.b64encode(photo_raw).decode("ascii")
    audio_b64 = base64.b64encode(audio_raw).decode("ascii")
    valid_ask_json = {
        "response": {
            "confidence": 0.9,
            "is_low_confidence": False,
            "segments": [{"seq": 0, "lang": "vi", "text": "Từ này là cup."}],
        },
        "card_candidates": [],
    }

    openai_bodies: list[str] = []

    def openai_handler(req: httpx.Request) -> httpx.Response:
        raw = req.content.decode("utf-8")
        openai_bodies.append(raw)
        content = "{broken" if len(openai_bodies) == 1 else json.dumps(valid_ask_json)
        return httpx.Response(200, json={"choices": [{"message": {"content": content}}]})

    openai_backend = OpenAICompatibleBackend(
        backend_kind="openai_compat",
        base_url="https://api.openai.com/v1",
        api_key="sk-test",
        max_repair_attempts=1,
        transport=httpx.MockTransport(openai_handler),
    )
    openai_backend.infer_ask(
        InferAskRequest(ask_id="ask-repair-media-oai", question_text="What is this?"),
        photo_buf=bytearray(photo_raw),
        audio_buf=bytearray(audio_raw),
    )
    assert len(openai_bodies) == 2
    assert photo_b64 in openai_bodies[0] and audio_b64 in openai_bodies[0]
    assert photo_b64 not in openai_bodies[1]
    assert audio_b64 not in openai_bodies[1]
    assert "image_url" not in openai_bodies[1]
    assert "input_audio" not in openai_bodies[1]

    gemini_bodies: list[str] = []

    def gemini_handler(req: httpx.Request) -> httpx.Response:
        raw = req.content.decode("utf-8")
        gemini_bodies.append(raw)
        content = "{broken" if len(gemini_bodies) == 1 else json.dumps(valid_ask_json)
        return httpx.Response(
            200,
            json={"candidates": [{"content": {"parts": [{"text": content}]}}]},
        )

    gemini_backend = GeminiApiBackend(
        api_key="AIza-test",
        max_repair_attempts=1,
        transport=httpx.MockTransport(gemini_handler),
    )
    gemini_backend.infer_ask(
        InferAskRequest(ask_id="ask-repair-media-gem", question_text="What is this?"),
        photo_buf=bytearray(photo_raw),
        audio_buf=bytearray(audio_raw),
    )
    assert len(gemini_bodies) == 2
    assert photo_b64 in gemini_bodies[0] and audio_b64 in gemini_bodies[0]
    assert photo_b64 not in gemini_bodies[1]
    assert audio_b64 not in gemini_bodies[1]
    assert "inlineData" not in gemini_bodies[1]

    valid_pam_json = {
        "overall": 88.0,
        "band": "GOOD",
        "confidence": 0.92,
        "words": [
            {
                "text": "cup",
                "score": 88.0,
                "phonemes": [{"expected": "k", "heard": "k", "score": 88.0}],
            }
        ],
    }
    pam_bodies: list[str] = []

    def pam_handler(req: httpx.Request) -> httpx.Response:
        raw = req.content.decode("utf-8")
        pam_bodies.append(raw)
        content = "{broken" if len(pam_bodies) == 1 else json.dumps(valid_pam_json)
        return httpx.Response(200, json={"choices": [{"message": {"content": content}}]})

    pam_backend = OpenAICompatibleBackend(
        backend_kind="openai_compat",
        base_url="https://api.openai.com/v1",
        api_key="sk-test",
        max_repair_attempts=1,
        transport=httpx.MockTransport(pam_handler),
    )
    try:
        pam_backend.infer_pronunciation(
            InferPronunciationRequest(
                reference_term="cup",
                target_language="en",
                audio_b64=audio_b64,
            ),
            audio_buf=bytearray(audio_raw),
        )
    finally:
        pam_backend.close()
        openai_backend.close()
        gemini_backend.close()

    assert len(pam_bodies) == 2
    assert audio_b64 in pam_bodies[0]
    assert audio_b64 not in pam_bodies[1]
    assert "input_audio" not in pam_bodies[1]


def test_shared_wall_clock_deadline_aborts_retry_when_budget_exhausted(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    import wordway_inference.backends as backends_mod

    openai_calls = 0

    def openai_handler(_req: httpx.Request) -> httpx.Response:
        nonlocal openai_calls
        openai_calls += 1
        return httpx.Response(200, json={"choices": [{"message": {"content": "{broken"}}]})

    ticks = iter([100.0, 100.0, 105.5])
    monkeypatch.setattr(backends_mod.time, "monotonic", lambda: next(ticks))

    openai_backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        timeout_seconds=5.0,
        max_repair_attempts=2,
        transport=httpx.MockTransport(openai_handler),
    )
    with pytest.raises(WorkerDomainError) as openai_exc:
        openai_backend.infer_ask(
            InferAskRequest(ask_id="ask-deadline-oai", question_text="What is this?"),
            photo_buf=None,
            audio_buf=None,
        )
    assert openai_calls == 1
    assert openai_exc.value.status_code == 504
    assert openai_exc.value.code == "INFERENCE_TIMEOUT"

    gemini_calls = 0

    def gemini_handler(_req: httpx.Request) -> httpx.Response:
        nonlocal gemini_calls
        gemini_calls += 1
        return httpx.Response(
            200,
            json={"candidates": [{"content": {"parts": [{"text": "{broken"}]}}]},
        )

    ticks_gem = iter([200.0, 200.0, 206.0])
    monkeypatch.setattr(backends_mod.time, "monotonic", lambda: next(ticks_gem))

    gemini_backend = GeminiApiBackend(
        api_key="AIza-test",
        timeout_seconds=5.0,
        max_repair_attempts=2,
        transport=httpx.MockTransport(gemini_handler),
    )
    with pytest.raises(WorkerDomainError) as gemini_exc:
        gemini_backend.infer_ask(
            InferAskRequest(ask_id="ask-deadline-gem", question_text="What is this?"),
            photo_buf=None,
            audio_buf=None,
        )
    assert gemini_calls == 1
    assert gemini_exc.value.status_code == 504
    assert gemini_exc.value.code == "INFERENCE_TIMEOUT"


def test_backends_reuse_single_pooled_httpx_client_and_close_cleanly(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    created_clients: list[httpx.Client] = []
    real_client_cls = httpx.Client

    def _make_client(*args: Any, **kwargs: Any) -> httpx.Client:
        client = real_client_cls(*args, **kwargs)
        created_clients.append(client)
        return client

    monkeypatch.setattr(httpx, "Client", _make_client)

    valid_json = {
        "response": {
            "confidence": 0.9,
            "is_low_confidence": False,
            "segments": [{"seq": 0, "lang": "vi", "text": "Từ phù hợp."}],
        },
        "card_candidates": [],
    }
    backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                json={"choices": [{"message": {"content": json.dumps(valid_json)}}]},
            )
        ),
    )
    for idx in range(3):
        backend.infer_ask(
            InferAskRequest(ask_id=f"ask-pool-{idx}", question_text="Hello"),
            photo_buf=None,
            audio_buf=None,
        )

    assert len(created_clients) == 1
    assert created_clients[0].is_closed is False
    backend.close()
    assert created_clients[0].is_closed is True


@pytest.mark.parametrize("backend_type", ["openai_compat", "gemini"])
@pytest.mark.parametrize(
    ("fault_kind", "expected_status", "expected_code"),
    [
        ("http_429", 429, "RATE_LIMITED"),
        ("http_500", 503, "SERVICE_UNAVAILABLE"),
        ("http_400", 502, "INFERENCE_UPSTREAM_ERROR"),
        ("malformed_json", 502, "INFERENCE_UPSTREAM_ERROR"),
        ("malformed_envelope", 502, "INFERENCE_UPSTREAM_ERROR"),
        ("timeout", 504, "INFERENCE_TIMEOUT"),
        ("network_error", 503, "SERVICE_UNAVAILABLE"),
    ],
)
def test_upstream_http_error_matrix_for_openai_and_gemini(
    backend_type: str,
    fault_kind: str,
    expected_status: int,
    expected_code: str,
) -> None:
    def _handler(req: httpx.Request) -> httpx.Response:
        if fault_kind == "http_429":
            return httpx.Response(429, json={"error": "rate limit"})
        if fault_kind == "http_500":
            return httpx.Response(500, json={"error": "upstream crash"})
        if fault_kind == "http_400":
            return httpx.Response(400, json={"error": "bad upstream request"})
        if fault_kind == "malformed_json":
            return httpx.Response(
                200,
                content=b"<html>not json</html>",
                headers={"Content-Type": "text/html"},
            )
        if fault_kind == "malformed_envelope":
            return httpx.Response(200, json={"unexpected": []})
        if fault_kind == "timeout":
            raise httpx.ReadTimeout("upstream timed out", request=req)
        raise httpx.ConnectError("connection refused", request=req)

    backend: OpenAICompatibleBackend | GeminiApiBackend
    if backend_type == "openai_compat":
        backend = OpenAICompatibleBackend(
            backend_kind="openai_compat",
            base_url="https://api.openai.com/v1",
            api_key="sk-test",
            transport=httpx.MockTransport(_handler),
        )
    else:
        backend = GeminiApiBackend(
            api_key="AIza-test",
            transport=httpx.MockTransport(_handler),
        )

    try:
        with pytest.raises(WorkerDomainError) as exc_info:
            backend.infer_ask(
                InferAskRequest(ask_id=f"ask-err-{backend_type}-{fault_kind}", question_text="Hi"),
                photo_buf=None,
                audio_buf=None,
            )
    finally:
        backend.close()

    assert exc_info.value.status_code == expected_status
    assert exc_info.value.code == expected_code


@pytest.mark.parametrize(
    ("target_lang", "level", "expected_prompt", "expected_lead"),
    [
        ("ja", "A1", "JLPT N5 (canonical A1)", "Ở trình độ JLPT N5, từ phù hợp là"),
        ("ja", "C1", "JLPT N1 (canonical C1)", "Ở trình độ JLPT N1, từ phù hợp là"),
        ("ko", "A2", "TOPIK 2 (canonical A2)", "Ở trình độ TOPIK 2, từ phù hợp là"),
        ("ko", "C1", "TOPIK 5–6 (canonical C1)", "Ở trình độ TOPIK 5–6, từ phù hợp là"),
        ("en", "A1", "CEFR A1", "Ở trình độ A1, từ phù hợp là"),
        ("fr", "B2", "CEFR B2", "Ở trình độ B2, từ phù hợp là"),
        ("zh", "A2", "HSK 2 (canonical A2)", "Ở trình độ HSK 2, từ phù hợp là"),
    ],
)
def test_native_proficiency_scale_injected_into_prompts_and_fixture(
    target_lang: TargetLanguageCode,
    level: Level,
    expected_prompt: str,
    expected_lead: str,
) -> None:
    openai_bodies: list[dict[str, Any]] = []
    gemini_bodies: list[dict[str, Any]] = []
    valid_json = {
        "response": {
            "confidence": 0.92,
            "is_low_confidence": False,
            "segments": [{"seq": 0, "lang": "vi", "text": "Giải thích ngắn gọn."}],
        },
        "card_candidates": [],
    }

    def openai_handler(req: httpx.Request) -> httpx.Response:
        openai_bodies.append(json.loads(req.content.decode("utf-8")))
        return httpx.Response(
            200,
            json={"choices": [{"message": {"content": json.dumps(valid_json)}}]},
        )

    def gemini_handler(req: httpx.Request) -> httpx.Response:
        gemini_bodies.append(json.loads(req.content.decode("utf-8")))
        return httpx.Response(
            200,
            json={"candidates": [{"content": {"parts": [{"text": json.dumps(valid_json)}]}}]},
        )

    request = InferAskRequest(
        ask_id=f"ask-scale-{target_lang}-{level}",
        native_language="vi",
        target_language=target_lang,
        level=level,
        question_text="Từ này gọi là gì?",
    )

    openai_backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        transport=httpx.MockTransport(openai_handler),
    )
    gemini_backend = GeminiApiBackend(
        api_key="AIza-test",
        transport=httpx.MockTransport(gemini_handler),
    )
    try:
        openai_backend.infer_ask(request, photo_buf=None, audio_buf=None)
        gemini_backend.infer_ask(request, photo_buf=None, audio_buf=None)
    finally:
        openai_backend.close()
        gemini_backend.close()

    openai_sys = openai_bodies[0]["messages"][0]["content"]
    openai_user = openai_bodies[0]["messages"][1]["content"][0]["text"]
    assert expected_prompt in openai_sys
    assert f"level: {expected_prompt}" in openai_user
    if target_lang in {"ja", "ko", "zh"}:
        assert "CEFR Level" not in openai_sys

    gemini_sys = gemini_bodies[0]["systemInstruction"]["parts"][0]["text"]
    gemini_user = gemini_bodies[0]["contents"][0]["parts"][0]["text"]
    assert expected_prompt in gemini_sys
    assert f"level: {expected_prompt}" in gemini_user

    fixture_out = FixtureInferenceBackend().infer_ask(request, photo_buf=None, audio_buf=None)
    assert fixture_out.response_payload["segments"][0]["text"] == expected_lead
    assert fixture_out.card_candidate_payloads[0]["difficulty"] == level
    assert format_native_level(target_lang, level) in expected_lead


@pytest.mark.parametrize(
    ("target_lang", "raw_difficulty", "expected_canonical"),
    [
        ("ja", "N5", "A1"),
        ("ja", "JLPT N4", "A2"),
        ("ja", "jlpt-n3", "B1"),
        ("ja", "JLPT N1+", "C2"),
        ("ja", "JLPT N5 (canonical A1)", "A1"),
        ("ko", "TOPIK 1", "A1"),
        ("ko", "TOPIK 3", "B1"),
        ("ko", "TOPIK 5–6", "C1"),
        ("ko", "TOPIK 6", "C2"),
        ("ko", "TOPIK 2 (canonical A2)", "A2"),
        ("zh", "HSK 2", "A2"),
        ("zh", "HSK 6", "C2"),
        ("en", "CEFR B2", "B2"),
        ("fr", "c1", "C1"),
    ],
)
def test_ask_normalizer_maps_native_difficulty_tokens_to_canonical_cefr(
    target_lang: TargetLanguageCode,
    raw_difficulty: str,
    expected_canonical: Difficulty,
) -> None:
    model_json = {
        "response": {
            "confidence": 0.91,
            "is_low_confidence": False,
            "segments": [{"seq": 0, "lang": "vi", "text": "Từ phù hợp là"}],
        },
        "card_candidates": [
            {
                "term": "matcha",
                "canonical_term": "matcha",
                "part_of_speech": "noun",
                "sense": "trà xanh",
                "phonetic": "matcha",
                "example": {"target": "Matcha", "native": "Trà xanh"},
                "topic": "Cafe",
                "difficulty": raw_difficulty,
            }
        ],
    }

    backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        max_repair_attempts=0,
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                json={"choices": [{"message": {"content": json.dumps(model_json)}}]},
            )
        ),
    )
    try:
        out = backend.infer_ask(
            InferAskRequest(
                ask_id=f"ask-norm-{target_lang}-{expected_canonical}",
                target_language=target_lang,
                level="A1",
                question_text="Cái này là gì?",
            ),
            photo_buf=None,
            audio_buf=None,
        )
    finally:
        backend.close()

    assert out.card_candidate_payloads[0]["difficulty"] == expected_canonical
    assert out.validated_candidates is not None
    assert out.validated_candidates[0].difficulty == expected_canonical


@pytest.mark.parametrize("bad_token", ["N6", "TOPIK 7", "HSK 9", "INVALID", "UNKNOWN (A1)"])
def test_ask_normalizer_rejects_unknown_difficulty_tokens(bad_token: str) -> None:
    assert normalize_difficulty_token(bad_token) is None
    model_json = {
        "response": {
            "confidence": 0.9,
            "is_low_confidence": False,
            "segments": [{"seq": 0, "lang": "vi", "text": "Từ phù hợp."}],
        },
        "card_candidates": [
            {
                "term": "cup",
                "canonical_term": "cup",
                "part_of_speech": "noun",
                "sense": "cái tách",
                "phonetic": "/kʌp/",
                "example": {"target": "A cup", "native": "Một cái tách"},
                "topic": "Dining",
                "difficulty": bad_token,
            }
        ],
    }
    backend = OpenAICompatibleBackend(
        backend_kind="vllm",
        base_url="http://vllm.internal:8000",
        max_repair_attempts=0,
        transport=httpx.MockTransport(
            lambda _r: httpx.Response(
                200,
                json={"choices": [{"message": {"content": json.dumps(model_json)}}]},
            )
        ),
    )
    try:
        with pytest.raises(WorkerDomainError) as exc_info:
            backend.infer_ask(
                InferAskRequest(ask_id="ask-bad-diff", target_language="ja", level="A1"),
                photo_buf=None,
                audio_buf=None,
            )
    finally:
        backend.close()

    assert exc_info.value.status_code == 502
    assert exc_info.value.code == "INFERENCE_CONTRACT_VIOLATION"
