import { generateKeyPairSync, sign } from "node:crypto";

function encodeDerLength(len: number): Buffer {
  if (len < 0x80) {
    return Buffer.from([len]);
  }
  const bytes: number[] = [];
  let remaining = len;
  while (remaining > 0) {
    bytes.unshift(remaining & 0xff);
    remaining >>= 8;
  }
  return Buffer.from([0x80 | bytes.length, ...bytes]);
}

function derTag(tag: number, content: Buffer): Buffer {
  return Buffer.concat([Buffer.from([tag]), encodeDerLength(content.length), content]);
}

function derSequence(items: readonly Buffer[]): Buffer {
  return derTag(0x30, Buffer.concat(items));
}

function derSet(items: readonly Buffer[]): Buffer {
  return derTag(0x31, Buffer.concat(items));
}

function derInteger(bytes: readonly number[]): Buffer {
  const buf = Buffer.from(bytes);
  const padded = buf[0] !== undefined && (buf[0] & 0x80) !== 0 ? Buffer.concat([Buffer.from([0x00]), buf]) : buf;
  return derTag(0x02, padded);
}

function derBitString(content: Buffer): Buffer {
  return derTag(0x03, Buffer.concat([Buffer.from([0x00]), content]));
}

function derUtf8String(value: string): Buffer {
  return derTag(0x0c, Buffer.from(value, "utf8"));
}

function derUtcTime(value: string): Buffer {
  return derTag(0x17, Buffer.from(value, "ascii"));
}

function derGeneralizedTime(value: string): Buffer {
  return derTag(0x18, Buffer.from(value, "ascii"));
}

function toPem(label: string, der: Buffer): string {
  const base64 = der.toString("base64");
  const lines = base64.match(/.{1,64}/g) ?? [];
  return `-----BEGIN ${label}-----\n${lines.join("\n")}\n-----END ${label}-----\n`;
}

// OID 1.2.840.10045.4.3.2 (ecdsa-with-SHA256)
const OID_ECDSA_SHA256 = Buffer.from([0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02]);
// OID 2.5.4.3 (commonName)
const OID_COMMON_NAME = Buffer.from([0x06, 0x03, 0x55, 0x04, 0x03]);

/**
 * Generates an ephemeral self-signed X.509 v3 P-256 certificate in pure `node:crypto`
 * without spawning any external `openssl` host CLI binary (`test-audit.md` #24).
 */
export function generateSelfSignedTestCert(commonName = "127.0.0.1"): {
  readonly keyPem: string;
  readonly certPem: string;
} {
  const { privateKey, publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
  const spkiDer = publicKey.export({ type: "spki", format: "der" });
  const algId = derSequence([OID_ECDSA_SHA256]);
  const name = derSequence([derSet([derSequence([OID_COMMON_NAME, derUtf8String(commonName)])])]);
  const validity = derSequence([
    derUtcTime("200101000000Z"),
    derGeneralizedTime("20990101000000Z"),
  ]);
  const versionV3 = derTag(0xa0, derInteger([0x02]));
  const serialNumber = derInteger([0x01, 0x23, 0x45, 0x67]);

  const tbsCertificate = derSequence([
    versionV3,
    serialNumber,
    algId,
    name,
    validity,
    name,
    spkiDer,
  ]);

  const signature = sign("sha256", tbsCertificate, privateKey);
  const certificateDer = derSequence([tbsCertificate, algId, derBitString(signature)]);

  return {
    keyPem: privateKey.export({ type: "pkcs8", format: "pem" }).toString(),
    certPem: toPem("CERTIFICATE", certificateDer),
  };
}
