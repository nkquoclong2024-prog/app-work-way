package com.wordway.shared.db

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver

fun createNativeSqlDriver(databaseName: String = "wordway.db"): SqlDriver =
    NativeSqliteDriver(
        schema = WordwayDatabase.Schema,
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
