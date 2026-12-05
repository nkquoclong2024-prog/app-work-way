package com.wordway.shared.core

import android.content.Context
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.db.createAndroidSqlDriver

fun createAndroidWordwayCore(
    context: Context,
    databaseName: String = "wordway.db",
    engine: Engine? = null,
): WordwayCore =
    WordwayCore(
        driver = createAndroidSqlDriver(context = context, databaseName = databaseName),
        engine = engine,
    )
