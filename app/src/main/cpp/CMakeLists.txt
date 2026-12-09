cmake_minimum_required(VERSION 3.22)
project(widesqlite C CXX)

add_library(widesqlite SHARED
        sqlite3.c
        native-lib.cpp)

# ---- This is where the 2000-column limit is raised ----
# SQLITE_MAX_COLUMN can be any value up to 32767.
target_compile_definitions(widesqlite PRIVATE
        SQLITE_MAX_COLUMN=8000
        SQLITE_MAX_VARIABLE_NUMBER=32766
        SQLITE_OMIT_LOAD_EXTENSION
        SQLITE_THREADSAFE=1)

target_link_libraries(widesqlite log)