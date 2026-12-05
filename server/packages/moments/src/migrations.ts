import { createHash } from "node:crypto";
import { readdir, readFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { Pool, type PoolConfig } from "pg";

export interface SqlQueryResult<Row extends Record<string, unknown> = Record<string, unknown>> {
  readonly rows: readonly Row[];
  readonly rowCount?: number | null;
}

/**
 * Minimal PostgreSQL execution port compatible with `pg.Pool`, `pg.PoolClient`,
 * and deterministic CI SQL contract test doubles.
 */
export interface SqlExecutor {
  query<Row extends Record<string, unknown> = Record<string, unknown>>(
    text: string,
    params?: readonly unknown[],
  ): Promise<SqlQueryResult<Row>>;
  transaction?<T>(fn: (tx: SqlExecutor) => Promise<T>): Promise<T>;
  close?(): Promise<void>;
}

export interface MigrationFile {
  readonly version: string;
  readonly filename: string;
  readonly checksum: string;
  readonly sql: string;
}

export interface MigrationRunResult {
  readonly applied: readonly string[];
  readonly skipped: readonly string[];
}

export interface RunMigrationsOptions {
  readonly migrationsDir?: string;
}

const DEFAULT_MIGRATIONS_DIR = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  "../../../migrations",
);

const CREATE_SCHEMA_MIGRATIONS_SQL = `
CREATE TABLE IF NOT EXISTS schema_migrations (
  version TEXT PRIMARY KEY,
  checksum CHAR(64) NOT NULL,
  applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
`.trim();

/**
 * Wraps a `pg.Pool` (or connection string / `PoolConfig`) behind the `SqlExecutor` port
 * with proper transaction acquire/commit/rollback/release semantics.
 */
export function createPgSqlExecutor(poolOrConfig: Pool | string | PoolConfig): SqlExecutor {
  const pool =
    poolOrConfig instanceof Pool
      ? poolOrConfig
      : typeof poolOrConfig === "string"
        ? new Pool({ connectionString: poolOrConfig })
        : new Pool(poolOrConfig);

  return {
    async query<Row extends Record<string, unknown> = Record<string, unknown>>(
      text: string,
      params?: readonly unknown[],
    ): Promise<SqlQueryResult<Row>> {
      const result = await pool.query<Row>(text, params ? [...params] : undefined);
      return {
        rows: result.rows,
        rowCount: result.rowCount,
      };
    },

    async transaction<T>(fn: (tx: SqlExecutor) => Promise<T>): Promise<T> {
      const client = await pool.connect();
      const txExecutor: SqlExecutor = {
        async query<Row extends Record<string, unknown> = Record<string, unknown>>(
          text: string,
          params?: readonly unknown[],
        ): Promise<SqlQueryResult<Row>> {
          const result = await client.query<Row>(text, params ? [...params] : undefined);
          return {
            rows: result.rows,
            rowCount: result.rowCount,
          };
        },
      };
      try {
        await client.query("BEGIN");
        const value = await fn(txExecutor);
        await client.query("COMMIT");
        return value;
      } catch (err) {
        try {
          await client.query("ROLLBACK");
        } catch {
          // Preserve original error if rollback also fails
        }
        throw err;
      } finally {
        client.release();
      }
    },

    async close(): Promise<void> {
      await pool.end();
    },
  };
}

export async function loadMomentsMigrations(
  migrationsDir: string = DEFAULT_MIGRATIONS_DIR,
): Promise<readonly MigrationFile[]> {
  const entries = await readdir(migrationsDir, { withFileTypes: true });
  const sqlFilenames = entries
    .filter((entry) => entry.isFile() && entry.name.endsWith(".sql"))
    .map((entry) => entry.name)
    .sort((a, b) => a.localeCompare(b));

  const files: MigrationFile[] = [];
  for (const filename of sqlFilenames) {
    const fullPath = path.join(migrationsDir, filename);
    const sql = await readFile(fullPath, "utf8");
    const checksum = createHash("sha256").update(sql, "utf8").digest("hex");
    const version = filename.replace(/\.sql$/i, "");
    files.push({ version, filename, checksum, sql });
  }
  return files;
}

async function withTransaction<T>(
  sql: SqlExecutor,
  fn: (tx: SqlExecutor) => Promise<T>,
): Promise<T> {
  if (sql.transaction) {
    return sql.transaction(fn);
  }
  return fn(sql);
}

/**
 * Executes versioned SQL migrations in lexical order against PostgreSQL,
 * skipping already-applied versions and failing fast if a checksum drifted.
 */
export async function runMomentsMigrations(
  sql: SqlExecutor,
  options: RunMigrationsOptions = {},
): Promise<MigrationRunResult> {
  const migrations = await loadMomentsMigrations(options.migrationsDir);
  await sql.query(CREATE_SCHEMA_MIGRATIONS_SQL);

  const existingResult = await sql.query<{ version: string; checksum: string }>(
    "SELECT version, checksum FROM schema_migrations ORDER BY version ASC",
  );
  const existingByVersion = new Map<string, string>();
  for (const row of existingResult.rows) {
    existingByVersion.set(row.version, row.checksum);
  }

  const applied: string[] = [];
  const skipped: string[] = [];

  for (const migration of migrations) {
    const recordedChecksum = existingByVersion.get(migration.version);
    if (recordedChecksum !== undefined) {
      if (recordedChecksum !== migration.checksum) {
        throw new Error(
          `Migration checksum mismatch for ${migration.version}: ` +
            `expected ${recordedChecksum}, found ${migration.checksum}`,
        );
      }
      skipped.push(migration.version);
      continue;
    }

    await withTransaction(sql, async (tx) => {
      await tx.query(migration.sql);
      await tx.query(
        "INSERT INTO schema_migrations (version, checksum) VALUES ($1, $2)",
        [migration.version, migration.checksum],
      );
    });
    applied.push(migration.version);
  }

  return { applied, skipped };
}
