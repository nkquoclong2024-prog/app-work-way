package com.wordway.shared.core

import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.db.createNativeSqlDriver

object WordwayIosFactory {
    fun createCore(
        databaseName: String = "wordway.db",
        engine: Engine? = null,
        momentsTransport: MomentsTransport? = null,
    ): WordwayCore =
        WordwayCore(
            driver = createNativeSqlDriver(databaseName = databaseName),
            engine = engine,
            momentsTransport = momentsTransport,
        )

    fun createViewModel(
        databaseName: String = "wordway.db",
        engine: Engine? = null,
        momentsTransport: MomentsTransport? = null,
    ): WordwayViewModel =
        WordwayViewModel(
            core = createCore(databaseName = databaseName, engine = engine, momentsTransport = momentsTransport),
        )

    fun createOfflineDemoViewModel(databaseName: String = "wordway.db"): WordwayViewModel =
        createViewModel(
            databaseName = databaseName,
            engine = LocalEngine.demo(),
            momentsTransport = InMemoryDemoMomentsTransport(),
        )
}
