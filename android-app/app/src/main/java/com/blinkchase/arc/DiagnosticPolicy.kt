package com.blinkchase.arc

import java.io.File

/** Pure rules kept independent of Android so ambiguous deaths are regression tested. */
object DiagnosticPolicy {
    private val routinePriorities = setOf("D", "I", "V", "DEBUG", "INFO", "VERBOSE")
    fun isRoutineFrameworkLog(level: String, tag: String, message: String): Boolean {
        if (level.uppercase() !in routinePriorities) return false
        val rate = message.startsWith("Requested frameRateCategory ") ||
            message.startsWith("setRequestedFrameRate frameRate=") || message.startsWith("call setFrameRateCategory")
        return when {
            tag.startsWith("VRI[") -> rate || message.startsWith("ViewPostIme pointer ")
            tag == "View" -> rate
            tag == "Kumiho-Kumiho" -> message == "getPackageName: com.blinkchase.arc"
            tag == "InputTransport" -> message.startsWith("Input channel constructed") ||
                message.startsWith("Input channel destroyed")
            tag == "WindowOnBackDispatcher" -> message.startsWith("setTopOnBackInvokedCallback")
            tag == "InsetsController" -> listOf("show(", "hide(", "Setting requestedVisibleTypes").any(message::startsWith)
            tag == "InsetsSourceConsumer" -> message.startsWith("applyRequestedVisibilityToControl")
            tag == "ImeTracker" -> listOf(" onRequestShow ", " onRequestHide ", " onShown", " onHidden").any { it in message }
            tag == "InputMethodManager" || tag == "InputMethodManagerUtils" ->
                message.startsWith("startInputInner") || message.startsWith("onPostWindowFocus")
            else -> false
        }
    }

    private val screenCredentials = Regex(
        """(?i)([?&](?:devid|devpassword|ssid|sspassword)=)[^&\s"'<>]*"""
    )

    fun classify(reason: Int?, completed: Boolean, javaFatal: Boolean = false): String = when {
        completed -> "Completed"
        javaFatal -> "Crash (Java/Kotlin)"
        reason == 5 -> "Crash (native)"
        reason == 4 -> "Crash (Java/Kotlin)"
        reason == 6 -> "ANR"
        reason == 3 -> "System termination (low memory)"
        reason == 1 -> "Deliberate process exit"
        reason == 16 -> "Application update"
        reason == 10 || reason == 11 -> "System/user termination"
        else -> "Unexpected Exit (unverified)"
    }

    fun matches(pid: Int, start: Long, end: Long?, exitPid: Int, exitTime: Long): Boolean =
        pid == exitPid && exitTime >= start && (end == null || exitTime <= end)

    fun redact(text: String, storageRoot: File? = null, filesDir: File? = null): String {
        // Detailed developer diagnostic reports preserve full paths, game names, and stack traces.
        // Only security-sensitive credentials, API keys, and tokens are filtered.
        return text
            .replace(Regex("content://[^\\r\\n\"']+"), "<content-uri>")
            .replace(screenCredentials, "$1<redacted>")
            .replace(Regex("(?i)(authorization\\s*[:=]\\s*)(?:Bearer|Basic)\\s+[^\\r\\n\"']+"), "$1<redacted>")
            .replace(Regex("(?i)(\"?(?:access[_-]?token|refresh[_-]?token|token|password|api[_-]?key|authorization)\"?\\s*[:=]\\s*)(\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|[^\\s,;}]+)"), "$1\"<redacted>\"")
            .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "<email>")
    }
}
