package com.laurio.charting.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * The on-phone database. On first launch it runs, in order:
 *  - db/schema.sql and db/seed.sql: copied at build time from the repo root, unchanged
 *  - db/v2_schema.sql and db/v2_seed.sql: the Android additions (app/src/main/assets/db)
 *  - every db/upgrade_N.sql up to DB_VERSION
 * A phone that already has an older version runs only the upgrades it is missing, so its data is kept.
 *
 * Plain SQLite, so schema.sql stays the single source of truth.
 * Encryption (SQLCipher) is planned for a later phase (ANDROID-DESIGN.md, Section 10).
 */
class ChartingDb(private val context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        SCRIPTS.forEach { runScript(db, it) }
        for (v in 2..DB_VERSION) UPGRADES[v]?.let { runScript(db, it) }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        for (v in (oldVersion + 1)..newVersion) UPGRADES[v]?.let { runScript(db, it) }
    }

    private fun runScript(db: SQLiteDatabase, asset: String) {
        val text = context.assets.open(asset).bufferedReader().use { it.readText() }
        SqlScript.split(text)
            .filterNot { it.startsWith("PRAGMA", ignoreCase = true) } // foreign keys are on via onConfigure
            .forEach { db.execSQL(it) }
    }

    companion object {
        const val DB_NAME = "charting.db"
        const val DB_VERSION = 7
        private val SCRIPTS = listOf(
            "db/schema.sql",
            "db/seed.sql",
            "db/v2_schema.sql",
            "db/v2_seed.sql",
        )
        /** Never edit an upgrade that has shipped to the phone; add a new one. */
        private val UPGRADES = mapOf(
            2 to "db/upgrade_2.sql",
            3 to "db/upgrade_3.sql",
            4 to "db/upgrade_4.sql",
            5 to "db/upgrade_5.sql",
            6 to "db/upgrade_6.sql",
            7 to "db/upgrade_7.sql",
        )
    }
}
