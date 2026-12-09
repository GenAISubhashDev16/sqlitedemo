package com.example.sqlitedemo

import android.content.Context
import java.io.OutputStream
import kotlin.random.Random

data class Respondent(val id: Long, val name: String, val age: Int)

/** One column of the table: its position, name and type. */
data class ColumnInfo(val no: Int, val name: String, val type: String)

/**
 * ONE table "survey":  id, name, age, question_1 .. question_3000  (+ any column you add later)
 * That is 3003 columns in a single table, possible only because of the custom SQLite build.
 *
 */
class SurveyRepository(context: Context) {

    companion object {
        const val DB_FILE = "survey_wide_3000.db"
        const val TABLE = "survey"

        const val DUMMY_COLUMNS = 3000     // question_1 .. question_3000, filled with dummy data
        const val SAMPLE_COUNT = 5         // random records created on first run
        const val MIN_AGE = 18
        const val MAX_AGE = 90

        private val COLUMN_NAME_REGEX = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")

        private val FIRST_NAMES = listOf(
            "Rahul", "Priya", "Amit", "Neha", "Sandeep", "Subhash", "Shubham",
            "Pooja", "Vikas", "Anjali", "Rohit", "Sneha", "Karan", "Manish",
            "Divya", "Arjun", "Kavita", "Deepak", "Nisha", "Sunil"
        )

        private val LAST_NAMES = listOf(
            "Sharma", "Verma", "Singh", "Gupta", "Kumar", "Yadav", "Mehta", "Joshi"
        )

        fun randomName(): String = "${FIRST_NAMES.random()} ${LAST_NAMES.random()}"

        fun randomAge(): Int = Random.nextInt(MIN_AGE, MAX_AGE + 1)

        fun isValidColumnName(name: String): Boolean = COLUMN_NAME_REGEX.matches(name)
    }

    private val db: WideDatabase

    // INSERT INTO survey (name, age, question_1 ... question_3000) VALUES (?, ?, ? ... )
    private val insertSql: String by lazy {
        val columns = StringBuilder("name, age")
        val marks = StringBuilder("?, ?")
        for (q in 1..DUMMY_COLUMNS) {
            columns.append(", question_").append(q)
            marks.append(", ?")
        }
        "INSERT INTO $TABLE ($columns) VALUES ($marks)"
    }

    init {
        val file = context.getDatabasePath(DB_FILE)
        file.parentFile?.mkdirs()

        db = WideDatabase.open(file.absolutePath)

        if (!tableExists()) {
            createTable()
            seedSampleData()
        }
    }

    // ------------------------------------------------------------ schema

    private fun tableExists(): Boolean =
        db.query(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf<String?>(TABLE)
        ).rows.isNotEmpty()

    private fun createTable() {
        val sb = StringBuilder(
            "CREATE TABLE $TABLE (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "name TEXT NOT NULL, " +
                    "age INTEGER NOT NULL"
        )
        for (q in 1..DUMMY_COLUMNS) sb.append(", question_").append(q).append(" TEXT")
        sb.append(")")

        db.execute(sb.toString())
    }

    private fun seedSampleData() {
        db.inTransaction {
            repeat(SAMPLE_COUNT) { addRespondent(randomName(), randomAge()) }
        }
    }

    // -------------------------------------------------------------- CRUD

    /** ADD: always a NEW row; all 3000 question columns get dummy data. Returns the new id. */
    fun addRespondent(name: String, age: Int): Long {

        val args = arrayOfNulls<String>(DUMMY_COLUMNS + 2)
        args[0] = name
        args[1] = age.toString()
        for (q in 1..DUMMY_COLUMNS) {
            args[q + 1] = "${randomName()}|${randomAge()}"
        }

        db.execute(insertSql, args)
        return db.lastInsertId()
    }

    /** UPDATE name and age of an existing row. The dummy data stays in the same row. */
    fun updateRespondent(id: Long, name: String, age: Int): Boolean =
        db.execute(
            "UPDATE $TABLE SET name = ?, age = ? WHERE id = ?",
            arrayOf<String?>(name, age.toString(), id.toString())
        ) > 0

    /** DELETE one row. */
    fun deleteRespondent(id: Long): Boolean =
        db.execute(
            "DELETE FROM $TABLE WHERE id = ?",
            arrayOf<String?>(id.toString())
        ) > 0

    /**
     * ADD A NEW COLUMN to the same table (all old rows get NULL).
     * If value is given, every existing row is filled with it.
     */
    fun addColumn(columnName: String, value: String?) {
        require(isValidColumnName(columnName)) {
            "Column name must start with a letter or _ and contain only letters, digits, _"
        }

        db.inTransaction {
            db.execute("ALTER TABLE $TABLE ADD COLUMN \"$columnName\" TEXT")
            if (!value.isNullOrEmpty()) {
                db.execute("UPDATE $TABLE SET \"$columnName\" = ?", arrayOf<String?>(value))
            }
        }
    }

    // -------------------------------------------------------------- READ

    /** All rows (id, name, age), newest first. */
    fun getAllRespondents(): List<Respondent> =
        db.query("SELECT id, name, age FROM $TABLE ORDER BY id DESC").rows.map {
            Respondent(it[0]?.toLongOrNull() ?: 0L, it[1] ?: "", it[2]?.toIntOrNull() ?: 0)
        }

    /** Every column of one row as (column name, value). Empty list if the id does not exist. */
    fun getRecordColumns(id: Long): List<Pair<String, String?>> {
        val result = db.query(
            "SELECT * FROM $TABLE WHERE id = ?",
            arrayOf<String?>(id.toString())
        )
        if (result.rows.isEmpty()) return emptyList()
        return result.columns.zip(result.rows[0])
    }

    /** Every column of the table (id, name, age, question_1 ... and the ones you added). */
    fun getTableColumns(): List<ColumnInfo> =
        db.query("SELECT cid, name, type FROM pragma_table_info('$TABLE') ORDER BY cid").rows.map {
            ColumnInfo((it[0]?.toIntOrNull() ?: 0) + 1, it[1] ?: "", it[2] ?: "")
        }

    // ----------------------------------------------------------- EXPORT

    private val exporter by lazy { TableExporter(db) }

    /** Names of all tables in the database. */
    fun listTables(): List<String> = exporter.tableNames()

    /** Text preview of a table (name, counts, first rows and columns). */
    fun previewTable(tableName: String): String = exporter.preview(tableName)

    /** Writes the whole table as JSON. Returns the number of rows. */
    fun exportJson(tableName: String, out: OutputStream): Int = exporter.writeJson(tableName, out)

    /** Writes the whole table as an Excel .xlsx file. Returns the number of rows. */
    fun exportXlsx(tableName: String, out: OutputStream): Int = exporter.writeXlsx(tableName, out)

    // ------------------------------------------------------------- INFO

    /** Number of columns in the table (id, name, age, 3000 dummy + added ones). */
    fun columnCount(): Int =
        db.query("SELECT COUNT(*) FROM pragma_table_info('$TABLE')")
            .rows.firstOrNull()?.firstOrNull()?.toIntOrNull() ?: 0

    fun maxColumns(): Int = db.maxColumns()

    fun sqliteVersion(): String = WideDatabase.sqliteVersion()

    fun close() = db.close()
}