package com.example.sqlitedemo

/** Result of a SELECT: column names + rows (null = SQL NULL). */
class QueryResult(val columns: List<String>, val rows: List<List<String?>>)

/**
 * Reusable wrapper around our custom-compiled SQLite (limit: SQLITE_MAX_COLUMN, default here 4000).
 * Copy this class + NativeSqlite.kt + the cpp folder to any project.
 *
 * IMPORTANT: use one instance from ONE thread (for example a single-thread executor).
 * Every function throws RuntimeException with the SQLite message when something fails.
 *
 *     val db = WideDatabase.open(path)
 *     db.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, a TEXT)")
 *     db.execute("INSERT INTO t (a) VALUES (?)", arrayOf("x"))
 *     val result = db.query("SELECT * FROM t WHERE id = ?", arrayOf("1"))
 */
class WideDatabase private constructor(private val handle: Long) {

    companion object {
        fun open(path: String): WideDatabase = WideDatabase(NativeSqlite.nativeOpen(path))

        fun sqliteVersion(): String = NativeSqlite.nativeVersion()
    }

    /** INSERT / UPDATE / DELETE / DDL. Returns the number of changed rows. */
    fun execute(sql: String, args: Array<String?>? = null): Int =
        NativeSqlite.nativeExecute(handle, sql, args)

    /** SELECT. */
    fun query(sql: String, args: Array<String?>? = null): QueryResult {

        val flat = NativeSqlite.nativeQuery(handle, sql, args)
            ?: return QueryResult(emptyList(), emptyList())

        val cols = flat[0]?.toIntOrNull() ?: 0
        if (cols == 0) return QueryResult(emptyList(), emptyList())

        val names = (1..cols).map { flat[it] ?: "" }

        val rows = ArrayList<List<String?>>()
        var pos = 1 + cols
        while (pos + cols <= flat.size) {
            rows.add(flat.asList().subList(pos, pos + cols).toList())
            pos += cols
        }
        return QueryResult(names, rows)
    }

    /** id of the last INSERT on this connection. */
    fun lastInsertId(): Long = NativeSqlite.nativeLastInsertId(handle)

    /** The compiled column limit. Shows 8000 when the custom build works. */
    fun maxColumns(): Int = NativeSqlite.nativeMaxColumns(handle)

    /** Runs the block in one transaction: all or nothing. */
    fun <T> inTransaction(block: () -> T): T {
        execute("BEGIN")
        try {
            val result = block()
            execute("COMMIT")
            return result
        } catch (e: Throwable) {
            try { execute("ROLLBACK") } catch (_: Throwable) { }
            throw e
        }
    }

    fun close() = NativeSqlite.nativeClose(handle)
}