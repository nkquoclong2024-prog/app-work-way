package com.wordway.shared.db

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.Properties

fun createInMemorySqlDriver(): SqlDriver {
    val properties =
        Properties().apply {
            put("foreign_keys", "true")
        }
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties)
    WordwayDatabase.Schema.create(driver)
    return driver
}
