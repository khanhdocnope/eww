package com.localfocusguard.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.localfocusguard.app.BuildConfig
import java.security.MessageDigest

/**
 * SQLite local-first. DDL được nhúng từ shared-schema/sql qua assets và kiểm tra SHA-256
 * với BuildConfig (tính lúc build từ cùng file) để tránh lệch contract.
 */
class DbHelper(private val context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // FK luôn bật trên mọi kết nối (PRAGMA trong DDL bị bỏ qua khi chạy script).
        db.setForeignKeyConstraintsEnabled(true)
        // busy_timeout trả về một dòng nên dùng rawQuery thay vì execSQL; đặt mỗi lần mở DB.
        try {
            db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
        } catch (_: Exception) {
            // Không chặn mở DB nếu ROM không cho đặt pragma này.
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        val ddl1 = readAsset("0001_init.sql")
        val ddl2 = readAsset("0002_indexes.sql")
        verifyChecksum(ddl1, BuildConfig.DDL_0001_SHA256, "0001_init.sql")
        verifyChecksum(ddl2, BuildConfig.DDL_0002_SHA256, "0002_indexes.sql")
        execScript(db, ddl1)
        execScript(db, ddl2)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Schema version 1. Khi thêm migration: chạy SQL mới theo thứ tự và tăng DB_VERSION.
    }

    private fun readAsset(name: String): String =
        context.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun verifyChecksum(sql: String, expected: String, name: String) {
        val digest = MessageDigest.getInstance("SHA-256").digest(sql.toByteArray(Charsets.UTF_8))
        val actual = digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        check(actual.equals(expected, ignoreCase = true)) {
            "DDL checksum mismatch cho $name: asset=$actual, build=$expected"
        }
    }

    private fun execScript(db: SQLiteDatabase, sql: String) {
        for (raw in sql.split(';')) {
            val stmt = raw.trim()
            if (stmt.isEmpty()) continue
            val firstCodeLine = stmt.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("--") }
            if (firstCodeLine == null) continue
            if (firstCodeLine.startsWith("PRAGMA", ignoreCase = true)) continue
            db.execSQL(stmt)
        }
    }

    companion object {
        const val DB_NAME = "focusguard.db"
        const val DB_VERSION = 1
    }
}
