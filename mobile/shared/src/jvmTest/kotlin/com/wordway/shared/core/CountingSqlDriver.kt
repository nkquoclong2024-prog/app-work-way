package com.wordway.shared.core

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement

internal class CountingSqlDriver(
    private val delegate: SqlDriver,
) : SqlDriver by delegate {
    var queryCount: Int = 0
        private set
    var writeCount: Int = 0
        private set
    val executedQueries = mutableListOf<String>()

    fun resetCounts() {
        queryCount = 0
        writeCount = 0
        executedQueries.clear()
    }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        queryCount += 1
        executedQueries.add(sql.trim())
        return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
    }

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        writeCount += 1
        return delegate.execute(identifier, sql, parameters, binders)
    }
}
