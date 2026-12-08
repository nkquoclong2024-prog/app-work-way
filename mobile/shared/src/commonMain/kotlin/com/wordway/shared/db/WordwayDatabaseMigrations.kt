package com.wordway.shared.db

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import com.wordway.shared.core.moments.MomentsSessionTokens
import com.wordway.shared.core.moments.SecureTokenStoragePort

/**
 * Copies legacy plaintext Moments bearer/refresh tokens from SQLite `moments_account` into
 * [secureTokenStorage] BEFORE SQLDelight migration `2.sqm` scrubs those columns to `NULL`
 * (Spec #92 / US-15, ADR-0009). Never overwrites tokens already present in [secureTokenStorage].
 */
internal fun migrateLegacyMomentsTokensBeforeSchemaUpgrade(
    driver: SqlDriver,
    secureTokenStorage: SecureTokenStoragePort,
) {
    if (secureTokenStorage.read() != null) {
        return
    }
    val hasMomentsAccountTable =
        driver
            .executeQuery(
                identifier = null,
                sql = "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'moments_account' LIMIT 1;",
                mapper = { cursor -> QueryResult.Value(cursor.next().value) },
                parameters = 0,
            ).value
    if (!hasMomentsAccountTable) {
        return
    }
    val legacyTokens =
        driver
            .executeQuery(
                identifier = null,
                sql =
                    """
                    SELECT access_token, refresh_token
                    FROM moments_account
                    WHERE age_gate_blocked = 0
                      AND account_id IS NOT NULL
                      AND length(trim(account_id)) > 0
                      AND access_token IS NOT NULL
                      AND length(trim(access_token)) > 0
                    ORDER BY updated_at_utc_ms DESC
                    LIMIT 1;
                    """.trimIndent(),
                mapper = { cursor ->
                    if (!cursor.next().value) {
                        QueryResult.Value(null)
                    } else {
                        val access = cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }
                        val refresh = cursor.getString(1)?.trim()?.takeIf { it.isNotEmpty() }
                        QueryResult.Value(
                            access?.let { MomentsSessionTokens(accessToken = it, refreshToken = refresh) },
                        )
                    }
                },
                parameters = 0,
            ).value
    if (legacyTokens != null) {
        secureTokenStorage.write(legacyTokens)
    }
}

/**
 * Cross-platform SQLDelight migration helper that preserves legacy plaintext Moments tokens into
 * [SecureTokenStoragePort] prior to executing `2.sqm` (`v2 -> v3` token scrub, ADR-0009).
 */
object WordwayDatabaseMigrations {
    const val LEGACY_TOKEN_SCRUB_VERSION: Long = 3L

    fun migratePreservingLegacyTokens(
        driver: SqlDriver,
        oldVersion: Long,
        newVersion: Long,
        secureTokenStorage: SecureTokenStoragePort?,
        vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> {
        if (secureTokenStorage != null && oldVersion <= 2L && newVersion >= LEGACY_TOKEN_SCRUB_VERSION) {
            migrateLegacyMomentsTokensBeforeSchemaUpgrade(
                driver = driver,
                secureTokenStorage = secureTokenStorage,
            )
        }
        return WordwayDatabase.Schema.migrate(
            driver = driver,
            oldVersion = oldVersion,
            newVersion = newVersion,
            callbacks = callbacks,
        )
    }

    fun schema(secureTokenStorage: SecureTokenStoragePort? = null): SqlSchema<QueryResult.Value<Unit>> =
        if (secureTokenStorage == null) {
            WordwayDatabase.Schema
        } else {
            object : SqlSchema<QueryResult.Value<Unit>> {
                override val version: Long = WordwayDatabase.Schema.version

                override fun create(driver: SqlDriver): QueryResult.Value<Unit> = WordwayDatabase.Schema.create(driver)

                override fun migrate(
                    driver: SqlDriver,
                    oldVersion: Long,
                    newVersion: Long,
                    vararg callbacks: AfterVersion,
                ): QueryResult.Value<Unit> =
                    migratePreservingLegacyTokens(
                        driver = driver,
                        oldVersion = oldVersion,
                        newVersion = newVersion,
                        secureTokenStorage = secureTokenStorage,
                        callbacks = callbacks,
                    )
            }
        }
}
