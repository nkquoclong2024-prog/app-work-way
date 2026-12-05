package com.wordway.shared.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver

fun createAndroidSqlDriver(
    context: Context,
    databaseName: String = "wordway.db",
): SqlDriver =
    AndroidSqliteDriver(
        schema = WordwayDatabase.Schema,
        context = context,
        name = databaseName,
        callback =
            object : AndroidSqliteDriver.Callback(WordwayDatabase.Schema) {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    db.setForeignKeyConstraintsEnabled(true)
                }
            },
    )
