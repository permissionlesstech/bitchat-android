package com.bitchat.android.conversations

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

internal inline fun <T> SQLiteDatabase.inTransaction(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    return try {
        val result = block()
        setTransactionSuccessful()
        result
    } finally {
        endTransaction()
    }
}

internal fun SQLiteDatabase.longForQuery(sql: String, args: Array<String>): Long =
    rawQuery(sql, args).use { cursor ->
        cursor.moveToFirst()
        cursor.getLong(0)
    }

private fun Cursor.index(column: String): Int = getColumnIndexOrThrow(column)
internal fun Cursor.string(column: String): String = getString(index(column))
internal fun Cursor.nullableString(column: String): String? =
    index(column).let { if (isNull(it)) null else getString(it) }
internal fun Cursor.int(column: String): Int = getInt(index(column))
internal fun Cursor.nullableInt(column: String): Int? =
    index(column).let { if (isNull(it)) null else getInt(it) }
internal fun Cursor.long(column: String): Long = getLong(index(column))
internal fun Cursor.nullableLong(column: String): Long? =
    index(column).let { if (isNull(it)) null else getLong(it) }
internal fun Cursor.boolean(column: String): Boolean = int(column) != 0
internal fun Cursor.blobOrNull(column: String): ByteArray? =
    index(column).let { if (isNull(it)) null else getBlob(it) }

internal fun Boolean.asInt(): Int = if (this) 1 else 0
