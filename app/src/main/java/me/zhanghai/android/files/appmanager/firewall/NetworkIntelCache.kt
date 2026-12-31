/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import java.io.File

/**
 * What was answered about addresses and names, so as not to ask again the same day, and the list of
 * trackers of Exodus. It tells where the person was connected, so it never goes to a backup. Blocking.
 * Without it nothing fails: things are only asked again.
 */
class NetworkIntelCache private constructor(context: Context, file: File) : SQLiteOpenHelper(context, file.path, null, 1) {
    class Entry(val json: String, val fetchedAt: Long)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE intel (id TEXT PRIMARY KEY NOT NULL, json TEXT NOT NULL, fetched_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX intel_fetched_at ON intel (fetched_at)")
        db.execSQL("CREATE TABLE meta (id TEXT PRIMARY KEY NOT NULL, json TEXT NOT NULL, fetched_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS intel")
        db.execSQL("DROP TABLE IF EXISTS meta")
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onUpgrade(db, oldVersion, newVersion)

    /** Also an old one: [isFresh] tells it. */
    fun get(id: String): Entry? = read(INTEL, id)

    /** Takes the oldest ones away when there are more than [MAX_ROWS]. */
    fun put(id: String, json: String, now: Long) {
        attempt {
            val db = writableDatabase
            write(db, INTEL, id, json, now)
            db.execSQL("DELETE FROM intel WHERE id IN (SELECT id FROM intel ORDER BY fetched_at DESC LIMIT -1 OFFSET $MAX_ROWS)")
        }
    }

    fun getMeta(id: String): Entry? = read(META, id)

    fun putMeta(id: String, json: String, now: Long) {
        attempt { write(writableDatabase, META, id, json, now) }
    }

    /** Forgets the addresses and names, and not the list of trackers. */
    fun clearIntel() {
        attempt { writableDatabase.delete(INTEL, null, null) }
    }

    private fun read(table: String, id: String): Entry? = attempt {
        readableDatabase.query(table, arrayOf("json", "fetched_at"), "id = ?", arrayOf(id), null, null, null).use {
            if (it.moveToFirst()) Entry(it.getString(0), it.getLong(1)) else null
        }
    }

    private fun write(db: SQLiteDatabase, table: String, id: String, json: String, now: Long) {
        val values = ContentValues().apply {
            put("id", id)
            put("json", json)
            put("fetched_at", now)
        }
        db.insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun <T> attempt(action: () -> T): T? = try {
        action()
    } catch (e: SQLiteException) {
        Log.w("OMFirewall", "The cache of the network failed", e)
        null
    }

    companion object {
        const val TTL_MS = 24 * 60 * 60 * 1000L
        const val MAX_ROWS = 2000
        private const val INTEL = "intel"
        private const val META = "meta"

        @Volatile
        private var instance: NetworkIntelCache? = null

        fun get(context: Context): NetworkIntelCache = instance ?: synchronized(this) {
            instance ?: context.applicationContext.let { app ->
                val folder = File(app.noBackupFilesDir, "firewall").apply { mkdirs() }
                NetworkIntelCache(app, File(folder, "network_intel.db")).also { instance = it }
            }
        }

        /** One from the future is of a clock that was wrong. */
        fun isFresh(fetchedAt: Long, now: Long, ttlMs: Long = TTL_MS): Boolean = now - fetchedAt in 0 until ttlMs
    }
}
