package com.blinkchase.arc

import org.json.JSONObject
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Export only typed fields. Local session JSON, free-form messages and Android trace
 * attachments are untrusted, including records created by older Arc versions. */
internal object DiagnosticReport {
    private val checkpoint = Regex("""[a-z][a-z0-9_]{0,80}_(?:begin|failed|ok|created)""")
    private val identity = Regex("""IDENTITY name=([A-Za-z0-9 ._+()-]{1,64}) version=([a-zA-Z0-9 ._+()-]{1,64}) extensions=""")
    private val signal = Regex("""^Signal \d{1,3} SIG[A-Z0-9]{2,12}\b""")
    private val frame = Regex("""^pc [a-fA-F0-9]{1,16} ([A-Za-z0-9_.+-]{1,90}\.so)\b""")
    private val sensitive = Regex("""(?i)password|devid|ssid|token|secret|api.?key|bearer|serial|username|authorization|credential""")
    private val statuses = setOf("Active", "Completed", "Failed to start", "Unresponsive (reopen Arc)",
        "Cancelled", "Crash (Java/Kotlin)", "Crash (native)", "ANR", "System termination (low memory)",
        "Deliberate process exit", "Application update", "System/user termination", "Unexpected Exit (unverified)")

    fun coreName(name: String): String =
        name.takeIf { it.matches(Regex("""[A-Za-z0-9_+.-]{1,80}_libretro(?:_android)?\.so|lib(?:arc_native|c\+\+_shared|androidx\.graphics\.path)\.so|startup|idle""")) &&
            !sensitive.containsMatchIn(it) } ?: "other"

    fun session(source: JSONObject): JSONObject = JSONObject().apply {
        for (key in listOf("start", "end", "build", "exitReason", "exitStatus", "exitTimestamp")) {
            (source.opt(key) as? Number)?.let { put(key, it.toLong()) }
        }
        fun field(key: String, format: String) {
            val value = source.optString(key)
            if (value.matches(Regex(format)) && !sensitive.containsMatchIn(value)) put(key, value)
        }
        field("appVersion", """\d{1,4}(?:\.\d{1,4}){1,3}(?:-[a-zA-Z0-9.]{1,16})?""")
        field("console", """Application|[A-Z0-9_]{1,32}""")
        field("abi", """(?:arm64-v8a|armeabi-v7a|x86_64|x86)(?:, (?:arm64-v8a|armeabi-v7a|x86_64|x86))*""")
        field("coreSha256", "[0-9a-f]{64}")
        // Only retain the device/model and Android prefix of Arc's historical device record.
        val device = source.optString("device").substringBefore("; ABI ")
        if (device.matches(Regex("""[\p{L}0-9 ._()+-]{1,90}; Android [\w. -]{1,25} API \d{1,3}""")) &&
            !sensitive.containsMatchIn(device)) put("device", device)
        put("core", coreName(source.optString("core")))
        put("status", source.optString("status").takeIf { it in statuses } ?: "Unknown")
        if (source.optBoolean("javaFatal")) put("javaFatal", true)
        if (source.has("diagnosticTestId")) put("diagnosticTest", true)
        for (key in listOf("checkpoint", "kotlinLastSuccess", "nativeCheckpoint", "lastSuccessfulCheckpoint")) {
            source.optString(key).trim().takeIf(::safeCheckpoint)?.let { put(key, it) }
        }
        identity.findAll(source.optString("nativeInfo")).lastOrNull()?.let {
            if (!sensitive.containsMatchIn(it.value)) {
                put("nativeCore", it.groupValues[1])
                put("nativeVersion", it.groupValues[2])
            }
        }
        signal.find(source.optString("traceSummary"))?.let { put("signal", it.value) }
        source.optJSONObject("dsBiosStatus")?.let { bios ->
            val statuses = JSONObject()
            for (name in listOf("bios7.bin", "bios9.bin", "firmware.bin")) {
                val row = bios.optJSONObject(name) ?: continue
                val status = row.optString("status")
                if (status in setOf("MISSING", "VALID", "INVALID", "UNVERIFIED")) {
                    statuses.put(name, if (row.optBoolean("zeroFilled")) "Zero-filled" else status)
                }
            }
            if (statuses.length() > 0) put("dsBiosStatus", statuses)
        }
        val location = source.optString("romFullPath")
        if (location.isNotBlank()) put("storage", if (location.startsWith("content:")) "SAF" else "File")
    }

    // Extract only controlled classifications, never forward arbitrary message text.
    private fun safeCheckpoint(value: String) = checkpoint.matches(value) && !sensitive.containsMatchIn(value)

    fun timeline(lines: Sequence<String>): String = lines.mapNotNull { line ->
        if (line.startsWith("{")) {
            val event = runCatching { JSONObject(line) }.getOrNull() ?: return@mapNotNull null
            when {
                event.optString("tag") == "Startup" ->
                    event.optString("message").substringBefore(' ').takeIf(::safeCheckpoint)
                event.optString("severity") == "Fatal" -> "Java fatal error"
                else -> null
            }
        } else {
            val message = line.substringAfter("CHECKPOINT ", "").trim()
            when {
                safeCheckpoint(message) -> message
                " Error pid=" in line || " Fatal pid=" in line -> when {
                    "dlopen" in line -> "Native library load error"
                    "SRAM" in line -> "Native SRAM error"
                    "Vulkan" in line -> "Native Vulkan error"
                    "EGL" in line -> "Native EGL error"
                    else -> "Native error"
                }
                else -> null
            }
        }
    }.toList().takeLast(80).joinToString("\n")

    fun write(output: OutputStream, sessions: List<JSONObject>, version: String, build: Int,
              device: String, storage: String, inventory: String, advanced: Boolean,
              journal: (Int) -> Sequence<String>) {
        ZipOutputStream(output).use { zip ->
            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            val reports = sessions.mapIndexed { i, record ->
                session(record).apply { put("sessionNumber", i + 1) }
            }
            entry("report.txt", "Arc diagnostics — checkpoints alone do not establish a cause.\n" +
                "Exported by Arc $version (build $build)\n$device\n$storage\n\n" +
                reports.mapIndexed { i, obj -> "Session ${i + 1}\n${obj.toString(2)}" }.joinToString("\n\n") +
                "\n\nInstalled native files:\n$inventory")
            entry("logs.txt", reports.indices.joinToString("\n\n") { i ->
                "Session ${i + 1}\n${timeline(journal(i))}"
            })
            if (advanced) entry("frames.txt", sessions.mapIndexed { i, obj ->
                val frames = obj.optString("traceSummary").lineSequence()
                    .mapNotNull { frame.find(it)?.value }.filterNot(sensitive::containsMatchIn).take(24).toList()
                "Session ${i + 1} (unsymbolicated)\n" + frames.joinToString("\n").ifEmpty { "No decoded native frames" }
            }.joinToString("\n\n"))
        }
    }
}
