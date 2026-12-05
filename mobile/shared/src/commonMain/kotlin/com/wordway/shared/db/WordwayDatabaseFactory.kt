package com.wordway.shared.db

import app.cash.sqldelight.db.SqlDriver

fun createWordwayDatabase(driver: SqlDriver): WordwayDatabase = WordwayDatabase(driver)
