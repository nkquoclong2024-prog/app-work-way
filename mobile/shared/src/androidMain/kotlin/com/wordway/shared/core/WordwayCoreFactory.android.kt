package com.wordway.shared.core

import android.content.Context
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.engine.LocalEngine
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

fun createOfflineDemoAndroidWordwayCore(
    context: Context,
    databaseName: String = "wordway.db",
): WordwayCore =
    createAndroidWordwayCore(
        context = context,
        databaseName = databaseName,
        engine = LocalEngine.demo(),
    )
