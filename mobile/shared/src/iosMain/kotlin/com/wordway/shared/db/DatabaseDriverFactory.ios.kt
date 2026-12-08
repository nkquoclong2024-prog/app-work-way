package com.wordway.shared.db

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import com.wordway.shared.core.moments.SecureTokenStoragePort

fun createNativeSqlDriver(
    databaseName: String = "wordway.db",
    secureTokenStorage: SecureTokenStoragePort? = null,
): SqlDriver =
    NativeSqliteDriver(
        schema = WordwayDatabaseMigrations.schema(secureTokenStorage),
        name = databaseName,
        onConfiguration = { config ->
            config.copy(
                extendedConfig =
                    config.extendedConfig.copy(
                        foreignKeyConstraints = true,
                    ),
            )
        },
    )
