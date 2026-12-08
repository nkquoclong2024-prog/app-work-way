import { existsSync, readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { load, validate as validateOpenApi } from "@scalar/openapi-parser";
import { readFiles } from "@scalar/openapi-parser/plugins/read-files";
import { Ajv2020 } from "ajv/dist/2020.js";
import type { AnySchemaObject, ValidateFunction } from "ajv/dist/2020.js";
import addFormatsModule from "ajv-formats";
import { parse as parseYaml } from "yaml";
import type {
  CardCandidateContract,
  ContractName,
  OpenApiSpecName,
  PronunciationAssessmentContract,
  ResponseContract,
  ValidationResult,
} from "./types.js";

export type * from "./types.js";

const SCHEMA_FILES: Readonly<Record<ContractName, string>> = {
  response: "response.schema.json",
  "card-candidate": "card-candidate.schema.json",
  "pronunciation-assessment": "pronunciation-assessment.schema.json",
};

const OPENAPI_FILES: Readonly<Record<OpenApiSpecName, string>> = {
  "cloud-v1": "cloud-v1.yaml",
  "moments-v1": "moments-v1.yaml",
};

const CONTRACT_NAMES: readonly ContractName[] = [
  "response",
  "card-candidate",
  "pronunciation-assessment",
];

type AddFormatsFn = (ajv: Ajv2020) => Ajv2020;

function resolveAddFormats(mod: unknown): AddFormatsFn {
  if (typeof mod === "function") {
    // Adapter boundary: ajv-formats exports the initializer directly under CJS/bundled ESM.
    return mod as AddFormatsFn;
  }
  if (
    typeof mod === "object" &&
    mod !== null &&
    "default" in mod &&
    typeof mod.default === "function"
  ) {
    // Adapter boundary: ajv-formats wraps its default export under NodeNext ESM interop.
    return mod.default as AddFormatsFn;
  }
  throw new Error("ajv-formats did not export a callable formats initializer");
}

const applyFormats: AddFormatsFn = resolveAddFormats(addFormatsModule);

export function locateContractsRoot(startDir?: string): string {
  const initialDir = startDir
    ? path.resolve(startDir)
    : path.dirname(fileURLToPath(import.meta.url));
  let current = initialDir;

  while (true) {
    const candidate = path.join(current, "contracts");
    if (existsSync(path.join(candidate, "schemas"))) {
      return candidate;
    }
    const parent = path.dirname(current);
    if (parent === current) {
      throw new Error(`Could not locate Wordway contracts/schemas directory from ${initialDir}`);
    }
    current = parent;
  }
}

export interface OpenApiValidationResult extends ValidationResult {
  readonly specName: OpenApiSpecName;
  readonly version: string | undefined;
  readonly document: Record<string, unknown> | undefined;
}

export interface ContractValidator {
  readonly contractsRoot: string;
  validateAllSchemas(): ValidationResult;
  validatePayload(contract: ContractName, payload: unknown): ValidationResult;
  parseResponse(payload: unknown): ResponseContract;
  parseCardCandidate(payload: unknown): CardCandidateContract;
  parsePronunciationAssessment(payload: unknown): PronunciationAssessmentContract;
  validateOpenApiSpec(specName: OpenApiSpecName): Promise<OpenApiValidationResult>;
}

function formatAjvErrors(validate: ValidateFunction): readonly string[] {
  return (validate.errors ?? []).map((err) => {
    const location = err.instancePath.length > 0 ? err.instancePath : "/";
    return `${location}: ${err.message ?? err.keyword}`;
  });
}

export function createContractValidator(contractsRoot = locateContractsRoot()): ContractValidator {
  const ajv = new Ajv2020({
    allErrors: true,
    strict: true,
    allowUnionTypes: true,
  });
  applyFormats(ajv);

  const schemas = new Map<ContractName, AnySchemaObject>();
  const compiled = new Map<ContractName, ValidateFunction>();

  for (const name of CONTRACT_NAMES) {
    const schemaPath = path.join(contractsRoot, "schemas", SCHEMA_FILES[name]);
    const schemaObj = JSON.parse(readFileSync(schemaPath, "utf8")) as AnySchemaObject;
    schemas.set(name, schemaObj);
    compiled.set(name, ajv.compile(schemaObj));
  }

  function validatePayload(contract: ContractName, payload: unknown): ValidationResult {
    const fn = compiled.get(contract);
    if (!fn) {
      return { valid: false, errors: [`Unknown contract: ${contract}`] };
    }
    const valid = Boolean(fn(payload));
    return {
      valid,
      errors: valid ? [] : formatAjvErrors(fn),
    };
  }

  function parseOrThrow<T>(contract: ContractName, payload: unknown): T {
    const result = validatePayload(contract, payload);
    if (!result.valid) {
      throw new Error(`Invalid ${contract} payload: ${result.errors.join("; ")}`);
    }
    return payload as T;
  }

  return {
    contractsRoot,
    validateAllSchemas(): ValidationResult {
      const errors: string[] = [];
      for (const name of CONTRACT_NAMES) {
        const schemaObj = schemas.get(name);
        if (!schemaObj) {
          errors.push(`Missing schema for ${name}`);
          continue;
        }
        const ok = ajv.validateSchema(schemaObj);
        if (!ok) {
          const schemaErrors = (ajv.errors ?? []).map(
            (err) => `${name} (${err.instancePath || "/"}): ${err.message ?? err.keyword}`,
          );
          errors.push(...schemaErrors);
        }
      }
      return { valid: errors.length === 0, errors };
    },
    validatePayload,
    parseResponse(payload: unknown): ResponseContract {
      return parseOrThrow<ResponseContract>("response", payload);
    },
    parseCardCandidate(payload: unknown): CardCandidateContract {
      return parseOrThrow<CardCandidateContract>("card-candidate", payload);
    },
    parsePronunciationAssessment(payload: unknown): PronunciationAssessmentContract {
      return parseOrThrow<PronunciationAssessmentContract>("pronunciation-assessment", payload);
    },
    async validateOpenApiSpec(specName: OpenApiSpecName): Promise<OpenApiValidationResult> {
      const specPath = path.join(contractsRoot, "openapi", OPENAPI_FILES[specName]);
      if (!existsSync(specPath)) {
        return {
          specName,
          valid: false,
          version: undefined,
          document: undefined,
          errors: [`OpenAPI specification not found at ${specPath}`],
        };
      }

      const rawYaml = readFileSync(specPath, "utf8");
      const parsedDoc = parseYaml(rawYaml) as Record<string, unknown>;
      const loaded = await load(specPath, {
        plugins: [readFiles()],
      });

      const loadErrors = (loaded.errors ?? []).map((err) => err.message);
      const validation = await validateOpenApi(loaded.filesystem);
      const validationErrors = (validation.errors ?? []).map((err) => err.message);
      const allErrors = [...loadErrors, ...validationErrors];

      return {
        specName,
        valid: validation.valid && allErrors.length === 0,
        version: typeof parsedDoc["openapi"] === "string" ? parsedDoc["openapi"] : undefined,
        document: parsedDoc,
        errors: allErrors,
      };
    },
  };
}
