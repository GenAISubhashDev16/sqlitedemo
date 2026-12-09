// JNI bridge between Kotlin (NativeSqlite.kt) and our own compiled SQLite.
// Package: com.example.sqlitedemo   Class: NativeSqlite
// If your package is different, change the "Java_com_example_sqlitedemo_" prefix below.

#include <jni.h>
#include <string>
#include <vector>
#include "sqlite3.h"

// ---------------------------------------------------------------- helpers

static void throwError(JNIEnv *env, const std::string &msg) {
    jclass cls = env->FindClass("java/lang/RuntimeException");
    if (cls != nullptr) {
        env->ThrowNew(cls, msg.c_str());
        env->DeleteLocalRef(cls);
    }
}

static std::string toStd(JNIEnv *env, jstring s) {
    if (s == nullptr) return "";
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c != nullptr ? c : "");
    if (c != nullptr) env->ReleaseStringUTFChars(s, c);
    return out;
}

// Prepares the SQL and binds every argument as text (NULL if the Kotlin value is null).
// SQLite converts text to the column type automatically (e.g. "25" -> INTEGER age).
// Returns nullptr and throws a Java exception on error.
static sqlite3_stmt *prepareBind(JNIEnv *env, sqlite3 *db, jstring jsql, jobjectArray jargs) {
    std::string sql = toStd(env, jsql);
    sqlite3_stmt *stmt = nullptr;

    if (sqlite3_prepare_v2(db, sql.c_str(), -1, &stmt, nullptr) != SQLITE_OK) {
        throwError(env, std::string("SQL error: ") + sqlite3_errmsg(db));
        return nullptr;
    }

    if (jargs != nullptr) {
        jsize n = env->GetArrayLength(jargs);
        for (jsize i = 0; i < n; i++) {
            jstring js = static_cast<jstring>(env->GetObjectArrayElement(jargs, i));
            if (js == nullptr) {
                sqlite3_bind_null(stmt, i + 1);
            } else {
                std::string v = toStd(env, js);
                sqlite3_bind_text(stmt, i + 1, v.c_str(), -1, SQLITE_TRANSIENT);
                env->DeleteLocalRef(js);   // thousands of args: free every local reference
            }
        }
    }
    return stmt;
}

// ------------------------------------------------------------------- JNI

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_sqlitedemo_NativeSqlite_nativeOpen(JNIEnv *env, jobject, jstring jpath) {
    std::string path = toStd(env, jpath);
    sqlite3 *db = nullptr;

    int rc = sqlite3_open_v2(path.c_str(), &db,
                             SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE, nullptr);
    if (rc != SQLITE_OK) {
        std::string msg = db != nullptr ? sqlite3_errmsg(db) : "cannot open database";
        if (db != nullptr) sqlite3_close(db);
        throwError(env, "Open failed: " + msg);
        return 0;
    }

    sqlite3_busy_timeout(db, 3000);
    return reinterpret_cast<jlong>(db);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_sqlitedemo_NativeSqlite_nativeClose(JNIEnv *, jobject, jlong handle) {
    sqlite3 *db = reinterpret_cast<sqlite3 *>(handle);
    if (db != nullptr) sqlite3_close(db);
}

// INSERT / UPDATE / DELETE / CREATE / ALTER / BEGIN / COMMIT ...
// Returns the number of changed rows.
extern "C" JNIEXPORT jint JNICALL
Java_com_example_sqlitedemo_NativeSqlite_nativeExecute(JNIEnv *env, jobject, jlong handle,
                                                       jstring jsql, jobjectArray jargs) {
    sqlite3 *db = reinterpret_cast<sqlite3 *>(handle);
    sqlite3_stmt *stmt = prepareBind(env, db, jsql, jargs);
    if (stmt == nullptr) return -1;

    int rc;
    while ((rc = sqlite3_step(stmt)) == SQLITE_ROW) { /* ignore rows */ }

    if (rc != SQLITE_DONE) {
        std::string msg = sqlite3_errmsg(db);
        sqlite3_finalize(stmt);
        throwError(env, "SQL error: " + msg);
        return -1;
    }

    sqlite3_finalize(stmt);
    return sqlite3_changes(db);
}

// SELECT. Result is ONE flat String array:
//   [0]                  = number of columns (as text)
//   [1 .. cols]          = column names
//   [cols+1 .. end]      = values, row after row (null for SQL NULL)
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_example_sqlitedemo_NativeSqlite_nativeQuery(JNIEnv *env, jobject, jlong handle,
                                                     jstring jsql, jobjectArray jargs) {
    sqlite3 *db = reinterpret_cast<sqlite3 *>(handle);
    sqlite3_stmt *stmt = prepareBind(env, db, jsql, jargs);
    if (stmt == nullptr) return nullptr;

    int cols = sqlite3_column_count(stmt);

    std::vector<std::string> names;
    for (int i = 0; i < cols; i++) {
        const char *n = sqlite3_column_name(stmt, i);
        names.emplace_back(n != nullptr ? n : "");
    }

    std::vector<std::string> values;
    std::vector<char> isNull;
    int rc;
    while ((rc = sqlite3_step(stmt)) == SQLITE_ROW) {
        for (int i = 0; i < cols; i++) {
            const unsigned char *t = sqlite3_column_text(stmt, i);
            if (t != nullptr) {
                values.emplace_back(reinterpret_cast<const char *>(t));
                isNull.push_back(0);
            } else {
                values.emplace_back();
                isNull.push_back(1);
            }
        }
    }

    if (rc != SQLITE_DONE) {
        std::string msg = sqlite3_errmsg(db);
        sqlite3_finalize(stmt);
        throwError(env, "SQL error: " + msg);
        return nullptr;
    }
    sqlite3_finalize(stmt);

    jsize total = 1 + cols + static_cast<jsize>(values.size());
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray out = env->NewObjectArray(total, strCls, nullptr);
    env->DeleteLocalRef(strCls);
    if (out == nullptr) return nullptr;

    auto put = [&](jsize index, const std::string &s) {
        jstring js = env->NewStringUTF(s.c_str());
        env->SetObjectArrayElement(out, index, js);
        env->DeleteLocalRef(js);          // keep the local reference table small
    };

    put(0, std::to_string(cols));
    for (int i = 0; i < cols; i++) put(1 + i, names[i]);
    for (size_t i = 0; i < values.size(); i++) {
        if (!isNull[i]) put(1 + cols + static_cast<jsize>(i), values[i]);
    }
    return out;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_sqlitedemo_NativeSqlite_nativeLastInsertId(JNIEnv *, jobject, jlong handle) {
    return static_cast<jlong>(sqlite3_last_insert_rowid(reinterpret_cast<sqlite3 *>(handle)));
}

// Proof that the limit was raised: returns the compiled column limit (4000).
extern "C" JNIEXPORT jint JNICALL
Java_com_example_sqlitedemo_NativeSqlite_nativeMaxColumns(JNIEnv *, jobject, jlong handle) {
    return sqlite3_limit(reinterpret_cast<sqlite3 *>(handle), SQLITE_LIMIT_COLUMN, -1);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_sqlitedemo_NativeSqlite_nativeVersion(JNIEnv *env, jobject) {
    return env->NewStringUTF(sqlite3_libversion());
}