from __future__ import annotations

import json
from pathlib import Path
from typing import Literal

import pytest
import yaml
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


def test_validate_all_schemas_reports_meta_schema_error(tmp_path: Path) -> None:
    schemas_dir = tmp_path / "schemas"
    fixtures_dir = tmp_path / "fixtures"
    schemas_dir.mkdir()
    fixtures_dir.mkdir()
    bad_schema = {"type": "not-a-valid-jsonschema-type"}
    for filename in (
        "response.schema.json",
        "card-candidate.schema.json",
        "pronunciation-assessment.schema.json",
    ):
        (schemas_dir / filename).write_text(json.dumps(bad_schema), encoding="utf-8")

    validator = ContractValidator(contracts_root=tmp_path)
    errors = validator.validate_all_schemas()
    assert len(errors) == 3
    assert all("not-a-valid-jsonschema-type" in err for err in errors)


@pytest.mark.parametrize("contract", CONTRACTS)
def test_accepts_and_round_trips_every_valid_golden_fixture(contract: ContractName) -> None:
    validator = ContractValidator()
    fixtures = _load_fixture_files(contract, "valid")

    for name, payload in fixtures:
        schema_errors = validator.validate_json_schema(contract, payload)
        assert schema_errors == [], f"{contract}/valid/{name} failed JSON Schema: {schema_errors}"

        model = validator.parse_payload(contract, payload)
        reserialized = json.loads(model.model_dump_json(exclude_unset=True))
        reparsed = validator.parse_payload(contract, reserialized)
        assert reparsed == model, f"Round-trip mismatch for {contract}/valid/{name}"

        reschema_errors = validator.validate_json_schema(contract, reserialized)
        assert reschema_errors == [], (
            f"Re-serialized {contract}/valid/{name} failed JSON Schema: {reschema_errors}"
        )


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


def test_cloud_openapi_omits_removed_scenario_fields_and_copy() -> None:
    cloud_spec_path = locate_contracts_root() / "openapi" / "cloud-v1.yaml"
    doc = yaml.safe_load(cloud_spec_path.read_text(encoding="utf-8"))

    asks_post = doc["paths"]["/asks"]["post"]
    asks_text = f"{asks_post.get('summary', '')}\n{asks_post.get('description', '')}".lower()
    assert "scenario" not in asks_text
    assert "f-14" not in asks_text
    assert "tình huống" not in asks_text

    ask_props = doc["components"]["schemas"]["CreateAskMultipartRequest"]["properties"]
    assert "scenario_id" not in ask_props
    for prop_name, prop_schema in ask_props.items():
        desc = str(prop_schema.get("description", "")).lower()
        assert "scenario" not in desc, f"{prop_name} description still references Scenario"
        assert "f-14" not in desc, f"{prop_name} description still references F-14"
        assert "tình huống" not in desc, f"{prop_name} description still references tình huống"
