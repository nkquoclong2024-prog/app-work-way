from __future__ import annotations

import json
from typing import Literal

import pytest
from pydantic import ValidationError

from wordway_inference.contracts import (
    ContractName,
    ContractValidator,
    OpenApiSpecName,
    locate_contracts_root,
)

CONTRACTS: tuple[ContractName, ...] = (
    "response",
    "card-candidate",
    "pronunciation-assessment",
)

OPENAPI_SPECS: tuple[OpenApiSpecName, ...] = ("cloud-v1", "moments-v1")


def _load_fixture_files(
    contract: ContractName,
    bucket: Literal["valid", "invalid"],
) -> list[tuple[str, object]]:
    fixture_dir = locate_contracts_root() / "fixtures" / contract / bucket
    assert fixture_dir.is_dir(), f"Missing fixture directory: {fixture_dir}"
    files = sorted(p for p in fixture_dir.iterdir() if p.is_file() and p.suffix == ".json")
    assert files, f"Expected non-empty fixtures in {fixture_dir}"
    return [(f.name, json.loads(f.read_text(encoding="utf-8"))) for f in files]


def test_all_canonical_json_schemas_pass_draft_2020_12_meta_schema() -> None:
    validator = ContractValidator()
    errors = validator.validate_all_schemas()
    assert errors == []


@pytest.mark.parametrize("contract", CONTRACTS)
def test_accepts_and_round_trips_every_valid_golden_fixture(contract: ContractName) -> None:
    validator = ContractValidator()
    fixtures = _load_fixture_files(contract, "valid")

    for name, payload in fixtures:
        schema_errors = validator.validate_json_schema(contract, payload)
        assert schema_errors == [], f"{contract}/valid/{name} failed JSON Schema: {schema_errors}"

        model = validator.parse_payload(contract, payload)
        round_tripped_payload = json.loads(model.model_dump_json(exclude_none=False))
        # Optional fields omitted in input may serialize as None only when nullable;
        # validate round-trip model equivalence and JSON Schema compliance.
        reparsed = validator.parse_payload(contract, model.model_dump(exclude_unset=True))
        assert reparsed == model, f"Round-trip mismatch for {contract}/valid/{name}"

        reserialized_for_schema = json.loads(model.model_dump_json(exclude_unset=True))
        reschema_errors = validator.validate_json_schema(contract, reserialized_for_schema)
        assert reschema_errors == [], (
            f"Re-serialized {contract}/valid/{name} failed JSON Schema: {reschema_errors}"
        )
        assert isinstance(round_tripped_payload, dict)


@pytest.mark.parametrize("contract", CONTRACTS)
def test_rejects_every_negative_golden_fixture_in_both_jsonschema_and_pydantic(
    contract: ContractName,
) -> None:
    validator = ContractValidator()
    fixtures = _load_fixture_files(contract, "invalid")

    for name, payload in fixtures:
        schema_errors = validator.validate_json_schema(contract, payload)
        assert schema_errors, f"Expected JSON Schema to reject {contract}/invalid/{name}"

        with pytest.raises((ValidationError, ValueError)):
            validator.parse_payload(contract, payload)


@pytest.mark.parametrize("spec_name", OPENAPI_SPECS)
def test_canonical_openapi_3_1_specs_validate_with_zero_errors(
    spec_name: OpenApiSpecName,
) -> None:
    validator = ContractValidator()
    errors = validator.validate_openapi_spec(spec_name)
    assert errors == [], f"OpenAPI 3.1 validation failed for {spec_name}: {errors}"
