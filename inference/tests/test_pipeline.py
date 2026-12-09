from __future__ import annotations

import base64

import pytest
from fastapi.testclient import TestClient
from pydantic import ValidationError

from wordway_inference.contracts import TargetLanguageCode
from wordway_inference.pipeline import (
    InferAskRequest,
    InferPronunciationRequest,
    StatelessInferenceWorker,
    WorkerDomainError,
    create_inference_app,
    ephemeral_media_buffer,
)


def test_ephemeral_media_buffer_zeroes_bytes_even_on_exception() -> None:
    secret_b64 = base64.b64encode(b"PRIVATE-LEARNER-PHOTO-BYTES").decode("ascii")
    captured: bytearray | None = None

    with pytest.raises(RuntimeError, match="boom"), ephemeral_media_buffer(secret_b64) as buf:
        assert buf is not None
        assert bytes(buf) == b"PRIVATE-LEARNER-PHOTO-BYTES"
        captured = buf
        raise RuntimeError("boom")

    assert captured is not None
    assert all(b == 0 for b in captured)


@pytest.mark.parametrize("target_lang", ["en", "ja", "ko", "zh", "fr"])
def test_worker_infers_contract_valid_multilingual_asks(
    target_lang: TargetLanguageCode,
) -> None:
    worker = StatelessInferenceWorker()
    photo_b64 = base64.b64encode(b"fake-webp-photo-payload").decode("ascii")

    out = worker.infer_ask(
        InferAskRequest(
            ask_id=f"ask-{target_lang}-01",
            native_language="vi",
            target_language=target_lang,
            level="B1",
            question_text="Cái này nói thế nào?",
            photo_b64=photo_b64,
        )
    )
    assert out.response.processing_mode == "CLOUD"
    assert out.response.target_language == target_lang
    assert "tình huống" not in out.response.segments[0].text.lower()
    assert len(out.card_candidates) == 1
    assert out.card_candidates[0].target_language == target_lang


def test_infer_ask_request_rejects_removed_scenario_id_field() -> None:
    with pytest.raises(ValidationError) as exc_info:
        InferAskRequest.model_validate(
            {
                "ask_id": "ask-removed-scenario-01",
                "question_text": "Cái này là gì?",
                "scenario_id": "order_restaurant",
            }
        )
    assert any(
        err["loc"] == ("scenario_id",) and err["type"] == "extra_forbidden"
        for err in exc_info.value.errors()
    )


def test_worker_pronunciation_enforces_english_calibration() -> None:
    worker = StatelessInferenceWorker()
    audio_b64 = base64.b64encode(b"0123456789abcdef0123456789abcdef").decode("ascii")

    en_out = worker.infer_pronunciation(
        InferPronunciationRequest(
            reference_term="cup",
            target_language="en",
            audio_b64=audio_b64,
        )
    )
    assert en_out.assessment.band == "GOOD"

    with pytest.raises(WorkerDomainError) as exc_info:
        worker.infer_pronunciation(
            InferPronunciationRequest(
                reference_term="お茶",
                target_language="ja",
                audio_b64=audio_b64,
            )
        )
    assert exc_info.value.status_code == 422
    assert exc_info.value.code == "LANGUAGE_NOT_CALIBRATED"


def test_asgi_worker_handles_readyz_ask_and_pronunciation_end_to_end() -> None:
    app = create_inference_app(StatelessInferenceWorker())
    with TestClient(app) as client:
        ready = client.get("/readyz")
        assert ready.status_code == 200
        ready_body = ready.json()
        assert ready_body["ready"] is True
        assert ready_body["persists_learner_media"] is False

        ask_res = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "asgi-e2e-ask-1",
                "native_language": "vi",
                "target_language": "fr",
                "level": "A2",
                "question_text": "Tách cà phê tiếng Pháp là gì?",
            },
        )
        assert ask_res.status_code == 200
        ask_body = ask_res.json()
        assert ask_body["response"]["target_language"] == "fr"
        assert ask_body["card_candidates"][0]["canonical_term"] == "tasse"

        pam_res = client.post(
            "/internal/v1/infer/pronunciation",
            json={
                "reference_term": "cup",
                "target_language": "en",
                "audio_b64": base64.b64encode(b"0123456789abcdef012345").decode("ascii"),
            },
        )
        assert pam_res.status_code == 200
        assert pam_res.json()["assessment"]["band"] == "GOOD"


def test_asgi_worker_sanitizes_validation_errors_without_echoing_media() -> None:
    app = create_inference_app(StatelessInferenceWorker())
    secret_photo = base64.b64encode(b"SENSITIVE-LEARNER-FACE-JPEG-BYTES").decode("ascii")

    with TestClient(app) as client:
        res = client.post(
            "/internal/v1/infer/ask",
            json={
                "ask_id": "bad-ask-1",
                "target_language": "invalid-lang",
                "photo_b64": secret_photo,
                "unexpected_secret_field": "SECRET-INPUT-VALUE-XYZ",
            },
        )

    assert res.status_code == 400
    assert secret_photo not in res.text
    assert "SECRET-INPUT-VALUE-XYZ" not in res.text
    assert "invalid-lang" not in res.text

    parsed = res.json()
    assert parsed["code"] == "BAD_REQUEST"
    assert isinstance(parsed.get("errors"), list)
    assert len(parsed["errors"]) >= 1
    for entry in parsed["errors"]:
        assert set(entry.keys()) == {"field", "type"}
    fields = {entry["field"] for entry in parsed["errors"]}
    assert "target_language" in fields
