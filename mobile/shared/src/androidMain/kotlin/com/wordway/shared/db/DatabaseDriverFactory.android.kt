package com.wordway.shared.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.wordway.shared.core.moments.SecureTokenStoragePort

fun createAndroidSqlDriver(
    context: Context,
    databaseName: String = "wordway.db",
    secureTokenStorage: SecureTokenStoragePort? = null,
): SqlDriver {
    val migrationSchema = WordwayDatabaseMigrations.schema(secureTokenStorage)
    return AndroidSqliteDriver(
        schema = migrationSchema,
        context = context,
        name = databaseName,
        callback =
            object : AndroidSqliteDriver.Callback(migrationSchema) {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    db.setForeignKeyConstraintsEnabled(true)
                }
            },
    )
}
