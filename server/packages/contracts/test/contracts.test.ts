import { readdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { createContractValidator, locateContractsRoot } from "../src/index.js";
import type { ContractName } from "../src/index.js";

const CONTRACTS: readonly ContractName[] = [
  "response",
  "card-candidate",
  "pronunciation-assessment",
];

function loadFixtureFiles(
  contractsRoot: string,
  contract: ContractName,
  bucket: "valid" | "invalid",
): Array<{ readonly name: string; readonly payload: unknown }> {
  const dir = path.join(contractsRoot, "fixtures", contract, bucket);
  const files = readdirSync(dir)
    .filter((entry) => entry.endsWith(".json"))
    .sort();
  return files.map((name) => ({
    name,
    payload: JSON.parse(readFileSync(path.join(dir, name), "utf8")) as unknown,
  }));
}

describe("Seam 2: Canonical JSON Schemas & Golden Fixtures (TypeScript)", () => {
  it("validates every canonical JSON Schema against Draft 2020-12 with zero errors", () => {
    const validator = createContractValidator();
    const report = validator.validateAllSchemas();

    expect(report.valid, report.errors.join("\n")).toBe(true);
    expect(report.errors).toEqual([]);

    const responseSchemaRaw = readFileSync(
      path.join(validator.contractsRoot, "schemas", "response.schema.json"),
      "utf8",
    );
    expect(responseSchemaRaw).not.toContain("image/text");
    expect(responseSchemaRaw).not.toContain("follow-up prompt");
    expect(responseSchemaRaw).toContain("photo/text");
    expect(responseSchemaRaw).toContain("follow-up Ask");

    const pronunciationSchemaRaw = readFileSync(
      path.join(validator.contractsRoot, "schemas", "pronunciation-assessment.schema.json"),
      "utf8",
    );
    expect(pronunciationSchemaRaw).toContain("GOOD (Tốt)");
    expect(pronunciationSchemaRaw).toContain("CLOSE (Gần đúng)");
    expect(pronunciationSchemaRaw).toContain("NEEDS_PRACTICE (Cần luyện)");
  });

  for (const contract of CONTRACTS) {
    it(`accepts every valid golden fixture for ${contract}`, () => {
      const contractsRoot = locateContractsRoot();
      const validator = createContractValidator();
      const fixtures = loadFixtureFiles(contractsRoot, contract, "valid");

      expect(fixtures.length).toBeGreaterThan(0);

      for (const fixture of fixtures) {
        const result = validator.validatePayload(contract, fixture.payload);
        expect(
          result.valid,
          `Expected valid fixture ${contract}/valid/${fixture.name} to pass, errors: ${result.errors.join("; ")}`,
        ).toBe(true);

        if (contract === "response") {
          expect(validator.parseResponse(fixture.payload)).toEqual(fixture.payload);
        } else if (contract === "card-candidate") {
          expect(validator.parseCardCandidate(fixture.payload)).toEqual(fixture.payload);
        } else {
          expect(validator.parsePronunciationAssessment(fixture.payload)).toEqual(fixture.payload);
        }
      }
    });

    it(`rejects every negative golden fixture for ${contract}`, () => {
      const contractsRoot = locateContractsRoot();
      const validator = createContractValidator();
      const fixtures = loadFixtureFiles(contractsRoot, contract, "invalid");

      expect(fixtures.length).toBeGreaterThan(0);

      for (const fixture of fixtures) {
        const result = validator.validatePayload(contract, fixture.payload);
        expect(
          result.valid,
          `Expected negative fixture ${contract}/invalid/${fixture.name} to be rejected`,
        ).toBe(false);
        expect(result.errors.length).toBeGreaterThan(0);

        expect(() => {
          if (contract === "response") {
            validator.parseResponse(fixture.payload);
          } else if (contract === "card-candidate") {
            validator.parseCardCandidate(fixture.payload);
          } else {
            validator.parsePronunciationAssessment(fixture.payload);
          }
        }).toThrow();
      }
    });
  }
});
