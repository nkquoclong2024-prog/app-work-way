from __future__ import annotations

import base64
import json
import threading
import urllib.error
import urllib.request

import pytest

from wordway_inference.pipeline import (
    InferAskRequest,
    InferPronunciationRequest,
    StatelessInferenceWorker,
    WorkerDomainError,
    create_internal_worker_server,
    ephemeral_media_buffer,
)


def test_ephemeral_media_buffer_zeroes_bytes_even_on_exception() -> None:
    secret_b64 = base64.b64encode(b"PRIVATE-LEARNER-PHOTO-BYTES").decode("ascii")
    captured: bytearray | None = None

    with pytest.raises(RuntimeError, match="boom"):
        with ephemeral_media_buffer(secret_b64) as buf:
            assert buf is not None
            assert bytes(buf) == b"PRIVATE-LEARNER-PHOTO-BYTES"
            captured = buf
            raise RuntimeError("boom")

    assert captured is not None
    assert all(b == 0 for b in captured)


@pytest.mark.parametrize("target_lang", ["en", "ja", "ko", "zh", "fr"])
def test_worker_infers_contract_valid_multilingual_asks_and_scenarios(target_lang: str) -> None:
    worker = StatelessInferenceWorker()
    photo_b64 = base64.b64encode(b"fake-webp-photo-payload").decode("ascii")

    out = worker.infer_ask(
        InferAskRequest(
            ask_id=f"ask-{target_lang}-01",
            native_language="vi",
            target_language=target_lang,  # type: ignore[arg-type]
            level="B1",
            question_text="Cái này nói thế nào?",
            scenario_id="order_restaurant",
            photo_b64=photo_b64,
        )
    )
    assert out.response.processing_mode == "CLOUD"
    assert out.response.target_language == target_lang
    assert len(out.card_candidates) == 1
    assert out.card_candidates[0].target_language == target_lang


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


def test_internal_worker_http_server_handles_health_ask_and_pam() -> None:
    worker = StatelessInferenceWorker()
    server = create_internal_worker_server(worker, host="127.0.0.1", port=0)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    base_url = f"http://127.0.0.1:{server.server_port}"

    try:
        with urllib.request.urlopen(f"{base_url}/internal/v1/health") as resp:
            health = json.loads(resp.read().decode("utf-8"))
        assert health["ready"] is True
        assert health["persists_learner_media"] is False

        ask_req = urllib.request.Request(
            f"{base_url}/internal/v1/infer/ask",
            data=json.dumps(
                {
                    "ask_id": "http-ask-1",
                    "native_language": "vi",
                    "target_language": "fr",
                    "level": "A2",
                    "question_text": "Tách cà phê tiếng Pháp là gì?",
                }
            ).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(ask_req) as resp:
            ask_body = json.loads(resp.read().decode("utf-8"))
        assert ask_body["response"]["target_language"] == "fr"
        assert ask_body["card_candidates"][0]["canonical_term"] == "tasse"

        pam_req = urllib.request.Request(
            f"{base_url}/internal/v1/infer/pronunciation",
            data=json.dumps(
                {
                    "reference_term": "cup",
                    "target_language": "en",
                    "audio_b64": base64.b64encode(b"0123456789abcdef012345").decode("ascii"),
                }
            ).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(pam_req) as resp:
            pam_body = json.loads(resp.read().decode("utf-8"))
        assert pam_body["assessment"]["band"] == "GOOD"
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)


def test_internal_worker_http_server_sanitizes_validation_errors_without_echoing_media() -> None:
    worker = StatelessInferenceWorker()
    server = create_internal_worker_server(worker, host="127.0.0.1", port=0)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    base_url = f"http://127.0.0.1:{server.server_port}"
    secret_photo = base64.b64encode(b"SENSITIVE-LEARNER-FACE-JPEG-BYTES").decode("ascii")

    try:
        bad_req = urllib.request.Request(
            f"{base_url}/internal/v1/infer/ask",
            data=json.dumps(
                {
                    "ask_id": "bad-ask-1",
                    "target_language": "invalid-lang",
                    "photo_b64": secret_photo,
                    "unexpected_secret_field": "SECRET-INPUT-VALUE-XYZ",
                }
            ).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with pytest.raises(urllib.error.HTTPError) as exc_info:
            urllib.request.urlopen(bad_req)

        assert exc_info.value.code == 400
        raw_body = exc_info.value.read().decode("utf-8")
        assert secret_photo not in raw_body
        assert "SECRET-INPUT-VALUE-XYZ" not in raw_body
        assert "invalid-lang" not in raw_body

        parsed = json.loads(raw_body)
        assert parsed["code"] == "BAD_REQUEST"
        assert isinstance(parsed.get("errors"), list)
        assert len(parsed["errors"]) >= 1
        for entry in parsed["errors"]:
            assert set(entry.keys()) == {"field", "type"}
        fields = {entry["field"] for entry in parsed["errors"]}
        assert "target_language" in fields
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)
