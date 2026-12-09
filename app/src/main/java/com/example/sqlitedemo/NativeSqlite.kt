package com.example.sqlitedemo

/**
 * Raw JNI bindings to our own compiled SQLite (see cpp/native-lib.cpp).
 * Do not call these directly: use WideDatabase.
 */
object NativeSqlite {

    init {
        System.loadLibrary("widesqlite")   // must match project()/add_library() in CMakeLists.txt
    }

    external fun nativeOpen(path: String): Long
    external fun nativeClose(handle: Long)
    external fun nativeExecute(handle: Long, sql: String, args: Array<String?>?): Int
    external fun nativeQuery(handle: Long, sql: String, args: Array<String?>?): Array<String?>?
    external fun nativeLastInsertId(handle: Long): Long
    external fun nativeMaxColumns(handle: Long): Int
    external fun nativeVersion(): String
}