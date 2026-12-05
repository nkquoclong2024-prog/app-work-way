package com.wordway.shared.core

import com.wordway.shared.core.engine.Engine
import com.wordway.shared.db.createNativeSqlDriver

object WordwayIosFactory {
    fun createCore(
        databaseName: String = "wordway.db",
        engine: Engine? = null,
    ): WordwayCore =
        WordwayCore(
            driver = createNativeSqlDriver(databaseName = databaseName),
            engine = engine,
        )

    fun createViewModel(
        databaseName: String = "wordway.db",
        engine: Engine? = null,
    ): WordwayViewModel =
        WordwayViewModel(
            core = createCore(databaseName = databaseName, engine = engine),
        )
}
