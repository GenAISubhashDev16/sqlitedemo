package com.example.sqlitedemo


import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Reads any table of the database BY NAME and writes it as JSON or Excel (.xlsx).
 *
 *  - Rows are read in batches of 50, so a table with 3000+ columns and many rows does not fill the memory.
 *  - The .xlsx file is built by hand (a zip of XML files), so NO extra library is needed.
 *  - Excel allows at most 16,384 columns and 1,048,576 rows per sheet. Our table has 3003 columns: fine.
 *
 * Use it from the database thread only (it uses the same WideDatabase).
 */
class TableExporter(private val db: WideDatabase) {

    companion object {
        private const val BATCH_ROWS = 50
        private const val EXCEL_MAX_COLUMNS = 16384
        private const val EXCEL_MAX_ROWS = 1_048_576
        private val JSON_NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    }

    private class Col(val name: String, type: String) {
        private val t = type.uppercase()
        val numeric = t.contains("INT") || t.contains("REAL") || t.contains("FLOA") ||
                t.contains("DOUB") || t.contains("NUM")
    }

    // ------------------------------------------------------------ table info

    /** Names of all real tables in the database. */
    fun tableNames(): List<String> =
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name"
        ).rows.map { it[0] ?: "" }

    // Table names are only used after they were found in sqlite_master (no SQL injection).
    private fun requireTable(table: String) {
        val all = tableNames()
        require(table in all) { "Table '$table' not found. Available: ${all.joinToString()}" }
    }

    private fun columns(table: String): List<Col> =
        db.query(
            "SELECT name, type FROM pragma_table_info(?) ORDER BY cid",
            arrayOf<String?>(table)
        ).rows.map { Col(it[0] ?: "", it[1] ?: "") }

    private fun quote(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

    fun rowCount(table: String): Long =
        db.query("SELECT COUNT(*) FROM ${quote(table)}")
            .rows.firstOrNull()?.firstOrNull()?.toLongOrNull() ?: 0L

    private fun forEachBatch(table: String, total: Long, block: (List<List<String?>>) -> Unit) {
        var offset = 0L
        while (offset < total) {
            val rows = db.query(
                "SELECT * FROM ${quote(table)} ORDER BY rowid LIMIT $BATCH_ROWS OFFSET $offset"
            ).rows
            if (rows.isEmpty()) break
            block(rows)
            offset += rows.size
        }
    }

    // --------------------------------------------------------------- preview

    /** Text to CHECK a table: name, column count, row count, first rows and first columns. */
    fun preview(table: String, maxRows: Int = 5, maxCols: Int = 8): String {
        requireTable(table)

        val cols = columns(table)
        val total = rowCount(table)
        val shown = cols.take(maxCols)

        val sb = StringBuilder()
        sb.append("Tables in database: ${tableNames().joinToString()}\n\n")
        sb.append("Table name: $table\n")
        sb.append("Columns: ${cols.size}\n")
        sb.append("Rows: $total\n\n")

        if (shown.isEmpty()) return sb.toString()

        sb.append(shown.joinToString("  |  ") { it.name }).append('\n')
        sb.append("-------------------------\n")

        val select = shown.joinToString(", ") { quote(it.name) }
        val rows = db.query("SELECT $select FROM ${quote(table)} ORDER BY rowid LIMIT $maxRows").rows
        for (row in rows) {
            sb.append(shown.indices.joinToString("  |  ") { row.getOrNull(it) ?: "NULL" }).append('\n')
        }

        if (cols.size > maxCols) {
            sb.append("\n... and ${cols.size - maxCols} more columns (Export gives you all of them)")
        }
        if (total > maxRows) {
            sb.append("\n... and ${total - maxRows} more rows")
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ JSON

    /** Writes the whole table as JSON. Returns the number of rows written. */
    fun writeJson(table: String, out: OutputStream): Int {
        requireTable(table)

        val cols = columns(table)
        val total = rowCount(table)
        val w = out.bufferedWriter(Charsets.UTF_8)

        val exportedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

        w.write("{\n")
        w.write("  \"table\": ${jsonString(table)},\n")
        w.write("  \"exported_at\": ${jsonString(exportedAt)},\n")
        w.write("  \"column_count\": ${cols.size},\n")
        w.write("  \"row_count\": $total,\n")
        w.write("  \"columns\": [${cols.joinToString(", ") { jsonString(it.name) }}],\n")
        w.write("  \"rows\": [")

        var written = 0
        forEachBatch(table, total) { rows ->
            for (row in rows) {
                w.write(if (written == 0) "\n" else ",\n")
                w.write("    {")
                for (i in cols.indices) {
                    if (i > 0) w.write(", ")
                    w.write(jsonString(cols[i].name))
                    w.write(": ")
                    w.write(jsonValue(cols[i], row.getOrNull(i)))
                }
                w.write("}")
                written++
            }
        }

        w.write(if (written == 0) "]\n}\n" else "\n  ]\n}\n")
        w.flush()
        return written
    }

    private fun jsonValue(col: Col, v: String?): String = when {
        v == null -> "null"
        col.numeric && JSON_NUMBER.matches(v) -> v
        else -> jsonString(v)
    }

    private fun jsonString(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch < ' ') sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    // ----------------------------------------------------------------- Excel

    /** Writes the whole table as an .xlsx file (sheet name = table name). Returns rows written. */
    fun writeXlsx(table: String, out: OutputStream): Int {
        requireTable(table)

        val cols = columns(table)
        val total = rowCount(table)

        require(cols.size <= EXCEL_MAX_COLUMNS) {
            "Excel supports at most $EXCEL_MAX_COLUMNS columns, this table has ${cols.size}. Use JSON."
        }
        require(total + 1 <= EXCEL_MAX_ROWS) { "Too many rows for one Excel sheet. Use JSON." }

        val letters = Array(cols.size) { columnLetters(it) }
        val zip = ZipOutputStream(out)

        fun entry(name: String, content: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }

        val header = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"

        entry(
            "[Content_Types].xml",
            header + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                    "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                    "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                    "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
                    "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" +
                    "</Types>"
        )

        entry(
            "_rels/.rels",
            header + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
                    "</Relationships>"
        )

        entry(
            "xl/workbook.xml",
            header + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" " +
                    "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">" +
                    "<sheets><sheet name=\"${xml(sheetName(table))}\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>"
        )

        entry(
            "xl/_rels/workbook.xml.rels",
            header + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
                    "</Relationships>"
        )

        // The sheet itself is streamed row by row
        zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
        val w = zip.bufferedWriter(Charsets.UTF_8)

        w.write(header)
        w.write("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>")

        // Row 1: column names
        w.write("<row r=\"1\">")
        for (i in cols.indices) {
            w.write("<c r=\"${letters[i]}1\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${xml(cols[i].name)}</t></is></c>")
        }
        w.write("</row>")

        // Data rows
        var rowNo = 2
        forEachBatch(table, total) { rows ->
            for (row in rows) {
                w.write("<row r=\"$rowNo\">")
                for (i in cols.indices) {
                    val v = row.getOrNull(i) ?: continue
                    val ref = "${letters[i]}$rowNo"
                    if (cols[i].numeric && JSON_NUMBER.matches(v)) {
                        w.write("<c r=\"$ref\"><v>$v</v></c>")
                    } else {
                        w.write("<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${xml(v)}</t></is></c>")
                    }
                }
                w.write("</row>")
                rowNo++
            }
        }

        w.write("</sheetData></worksheet>")
        w.flush()
        zip.closeEntry()
        zip.finish()
        zip.flush()

        return rowNo - 2
    }

    // 0 -> A, 25 -> Z, 26 -> AA, 3002 -> DKM (the 3003rd column)
    private fun columnLetters(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            val r = (n - 1) % 26
            sb.append('A' + r)
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }

    // Excel sheet names: max 31 characters and none of  [ ] : * ? / \
    private fun sheetName(table: String): String =
        table.replace(Regex("[\\[\\]:*?/\\\\]"), "_").take(31).ifEmpty { "Sheet1" }

    // Escapes XML and drops characters that are not allowed in XML 1.0
    private fun xml(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            when {
                ch == '&' -> sb.append("&amp;")
                ch == '<' -> sb.append("&lt;")
                ch == '>' -> sb.append("&gt;")
                ch == '"' -> sb.append("&quot;")
                ch.code < 0x20 && ch != '\t' && ch != '\n' && ch != '\r' -> { /* skip */ }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}