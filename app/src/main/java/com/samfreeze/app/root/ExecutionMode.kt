package com.samfreeze.app.root

enum class ExecutionMode(val prefValue: String) {
    AUTO("auto"),
    ROOT("root"),
    SHIZUKU("shizuku");

    companion object {
        fun fromPref(value: String?): ExecutionMode =
            entries.firstOrNull { it.prefValue == value } ?: AUTO
    }
}

enum class ActiveBackend {
    ROOT,
    SHIZUKU,
    NONE
}

enum class ShizukuStatus {
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    GRANTED
}
