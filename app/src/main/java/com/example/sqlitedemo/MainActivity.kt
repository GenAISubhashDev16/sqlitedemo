package com.example.sqlitedemo

import android.graphics.Color
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    // All database work runs on this ONE thread (the native wrapper is not thread-safe per instance)
    private val executor = Executors.newSingleThreadExecutor()
    private var repo: SurveyRepository? = null          // only touched on the executor thread
    private lateinit var edtId: EditText
    private lateinit var edtName: EditText
    private lateinit var edtAge: EditText
    private lateinit var edtColumnName: EditText
    private lateinit var edtColumnValue: EditText
    private lateinit var edtTableName: EditText
    private lateinit var txtStatus: TextView
    private lateinit var txtStats: TextView
    private lateinit var listRespondents: ListView

    private lateinit var adapter: ArrayAdapter<String>
    private val items = ArrayList<String>()
    private var rows: List<Respondent> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        edtId = findViewById(R.id.edtId)
        edtName = findViewById(R.id.edtName)
        edtAge = findViewById(R.id.edtAge)
        edtColumnName = findViewById(R.id.edtColumnName)
        edtColumnValue = findViewById(R.id.edtColumnValue)
        edtTableName = findViewById(R.id.edtTableName)
        txtStatus = findViewById(R.id.txtStatus)
        txtStats = findViewById(R.id.txtStats)
        listRespondents = findViewById(R.id.listRespondents)

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, items)
        listRespondents.adapter = adapter

        findViewById<Button>(R.id.btnAdd).setOnClickListener { addRecord() }
        findViewById<Button>(R.id.btnUpdate).setOnClickListener { updateRecord() }
        findViewById<Button>(R.id.btnDelete).setOnClickListener { deleteRecord() }
        findViewById<Button>(R.id.btnShowTableColumns).setOnClickListener { showTableColumns() }
        findViewById<Button>(R.id.btnShowColumns).setOnClickListener { showColumns() }
        findViewById<Button>(R.id.btnAddColumn).setOnClickListener { addColumn() }
        findViewById<Button>(R.id.btnPreview).setOnClickListener { previewTable() }
        findViewById<Button>(R.id.btnExportJson).setOnClickListener { exportTable(true) }
        findViewById<Button>(R.id.btnExportExcel).setOnClickListener { exportTable(false) }

        // Tap a row: its id, name and age go into the inputs, ready for Update / Delete
        listRespondents.setOnItemClickListener { _, _, position, _ ->
            rows.getOrNull(position)?.let {
                edtId.setText(it.id.toString())
                edtName.setText(it.name)
                edtAge.setText(it.age.toString())
                showStatus("Loaded ID ${it.id}. Edit and tap Update, or tap Delete.")
            }
        }

        // First task opens (and on first run creates + fills) the database
        runDatabaseTask { r -> loadList(r, "Ready") }
    }

    // ------------------------------------------------------------ buttons

    private fun addRecord() {
        val name = edtName.text.toString().trim()
        val age = edtAge.text.toString().toIntOrNull()

        if (name.isEmpty() || age == null || age <= 0) {
            showStatus("Enter a valid name and age", true)
            return
        }

        runDatabaseTask { r ->
            val id = r.addRespondent(name, age)
            runOnUiThread { clearInputs() }
            loadList(r, "Added ID $id with ${SurveyRepository.DUMMY_COLUMNS} dummy columns")
        }
    }

    private fun updateRecord() {
        val id = edtId.text.toString().toLongOrNull()
        val name = edtName.text.toString().trim()
        val age = edtAge.text.toString().toIntOrNull()

        if (id == null || id <= 0) {
            showStatus("Enter the ID to update (or tap a record)", true)
            return
        }
        if (name.isEmpty() || age == null || age <= 0) {
            showStatus("Enter a valid name and age", true)
            return
        }

        runDatabaseTask { r ->
            if (r.updateRespondent(id, name, age)) {
                runOnUiThread { clearInputs() }
                loadList(r, "Updated ID $id")
            } else {
                showStatus("ID $id not found", true)
            }
        }
    }

    private fun deleteRecord() {
        val id = edtId.text.toString().toLongOrNull()

        if (id == null || id <= 0) {
            showStatus("Enter the ID to delete (or tap a record)", true)
            return
        }

        runDatabaseTask { r ->
            if (r.deleteRespondent(id)) {
                runOnUiThread { clearInputs() }
                loadList(r, "Deleted ID $id")
            } else {
                showStatus("ID $id not found", true)
            }
        }
    }

    private fun addColumn() {
        val columnName = edtColumnName.text.toString().trim()
        val value = edtColumnValue.text.toString().trim().ifEmpty { null }

        if (!SurveyRepository.isValidColumnName(columnName)) {
            showStatus("Column name: start with a letter or _, then letters, digits or _", true)
            return
        }

        runDatabaseTask { r ->
            r.addColumn(columnName, value)
            runOnUiThread {
                edtColumnName.setText("")
                edtColumnValue.setText("")
            }
            loadList(r, "Column '$columnName' added to the same table")
        }
    }

    // Popup: ALL columns of the single table (No | Column name | Type), no ID needed
    private fun showTableColumns() {
        runDatabaseTask { r ->
            val columns = r.getTableColumns()

            val sb = StringBuilder()
            sb.append("Total columns in table '${SurveyRepository.TABLE}': ${columns.size}\n")
            sb.append("Compiled column limit: ${r.maxColumns()}\n\n")
            sb.append("No  |  Column  |  Type\n")
            sb.append("-------------------------\n")
            for (c in columns) {
                sb.append("${c.no}  |  ${c.name}  |  ${c.type}\n")
            }

            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("All columns (${columns.size})")
                    .setMessage(sb.toString())
                    .setPositiveButton("Close", null)
                    .show()
            }
        }
    }

    // Popup: id, name, age, then every other column of that row
    private fun showColumns() {
        val id = edtId.text.toString().toLongOrNull()

        if (id == null || id <= 0) {
            showStatus("Enter the ID (or tap a record) to see its columns", true)
            return
        }

        runDatabaseTask { r ->
            val columns = r.getRecordColumns(id)

            if (columns.isEmpty()) {
                showStatus("ID $id not found", true)
                return@runDatabaseTask
            }

            val fixedNames = setOf("id", "name", "age")
            val fixed = columns.filter { it.first in fixedNames }
            val rest = columns.filter { it.first !in fixedNames }

            val sb = StringBuilder()
            fixed.forEach { (col, value) -> sb.append("$col: ${value ?: ""}\n") }
            sb.append("\nColumns in this row: ${columns.size}\n")
            sb.append("Columns after id, name, age: ${rest.size}\n\n")
            sb.append("No  |  Name  |  Age\n")
            sb.append("-------------------------\n")

            for ((col, value) in rest) {
                val parts = value?.split("|", limit = 2)
                if (col.startsWith("question_") && parts != null && parts.size == 2) {
                    sb.append("${col.removePrefix("question_")}  |  ${parts[0]}  |  ${parts[1]}\n")
                } else {
                    // columns you added yourself
                    sb.append("$col = ${value ?: "(empty)"}\n")
                }
            }

            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("Record $id")
                    .setMessage(sb.toString())
                    .setPositiveButton("Close", null)
                    .show()
            }
        }
    }

    // CHECK: popup with table name, columns, rows and the first few records
    private fun previewTable() {
        runDatabaseTask { r ->
            val table = tableNameInput()
            val tables = r.listTables()

            if (table !in tables) {
                showStatus("Table '$table' not found. Available: ${tables.joinToString()}", true)
                return@runDatabaseTask
            }

            val text = r.previewTable(table)
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("Table: $table")
                    .setMessage(text)
                    .setPositiveButton("Close", null)
                    .show()
            }
        }
    }

    // DOWNLOAD: saves the whole table as JSON or Excel into the Downloads folder
    private fun exportTable(asJson: Boolean) {
        runDatabaseTask { r ->
            val table = tableNameInput()
            val tables = r.listTables()

            if (table !in tables) {
                showStatus("Table '$table' not found. Available: ${tables.joinToString()}", true)
                return@runDatabaseTask
            }

            showStatus("Exporting table '$table' ... please wait")

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val extension = if (asJson) "json" else "xlsx"
            val mime = if (asJson) "application/json"
            else "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            val fileName = "${table}_$stamp.$extension"

            var rows = 0
            val location = DownloadSaver.save(applicationContext, fileName, mime) { out ->
                rows = if (asJson) r.exportJson(table, out) else r.exportXlsx(table, out)
            }

            showStatus("Saved table '$table' ($rows rows) as $extension: $location")
        }
    }

    private fun tableNameInput(): String =
        edtTableName.text.toString().trim().ifEmpty { SurveyRepository.TABLE }

    // ------------------------------------------------------------ helpers

    // Must run on the database thread
    private fun loadList(r: SurveyRepository, message: String) {
        val all = r.getAllRespondents()
        val columns = r.columnCount()
        val limit = r.maxColumns()
        val version = r.sqliteVersion()

        runOnUiThread {
            rows = all
            items.clear()
            all.forEach { items.add("ID ${it.id}   |   ${it.name}   |   Age ${it.age}") }
            adapter.notifyDataSetChanged()

            showStatus(message)
            txtStats.text =
                "Records: ${all.size}  |  Columns in table: $columns  |  Limit: $limit  |  SQLite $version"
        }
    }

    private fun clearInputs() {
        edtId.setText("")
        edtName.setText("")
        edtAge.setText("")
        edtName.requestFocus()
    }

    private fun showStatus(message: String, isError: Boolean = false) {
        runOnUiThread {
            txtStatus.text = message
            txtStatus.setTextColor(Color.parseColor(if (isError) "#B91C1C" else "#15803D"))
            txtStatus.setBackgroundColor(Color.parseColor(if (isError) "#FEE2E2" else "#DCFCE7"))
        }
    }

    private fun runDatabaseTask(task: (SurveyRepository) -> Unit) {
        executor.execute {
            try {
                val r = repo ?: SurveyRepository(applicationContext).also { repo = it }
                task(r)
            } catch (e: Throwable) {
                showStatus("Error: ${e.message}", true)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.execute { repo?.close(); repo = null }
        executor.shutdown()
    }
}