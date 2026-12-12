package com.blinkchase.arc

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class DiagnosticReportTest {
    @Test fun standardAndAdvancedZipEntriesExcludePrivateHistoryAndUntrustedLogs() {
        val privateData = """C:\Users\privateFixture\file /storage/emulated/0 content://fixture/tree/primary%3A
            serial=privateFixture Authorization: Bearer privateFixture api_key=privateFixture
            ?devid=privateFixture&devpassword=privateFixture&ssid=privateFixture&sspassword=privateFixture"""
        val session = JSONObject().put("start", 123L).put("appVersion", "1.7.0").put("build", 7)
            .put("status", "Crash (native)").put("core", "desmume_libretro_android.so")
            .put("nativeInfo", "IDENTITY name=DeSmuME version=0.9.13 extensions=nds\nOPTION $privateData")
            .put("traceSummary", "Signal 11 SIGSEGV; thread 123\npc abc libc.so $privateData")
            .put("romFullPath", privateData).put("checkpoint", "rom_loaded_ok")
            .put("id", "privateFixture").put("gameName", "HiddenTitle").put("device", privateData)
            .put("dsBiosStatus", JSONObject().put("bios7.bin", JSONObject()
                .put("status", "INVALID").put("zeroFilled", true).put("detail", privateData)))
            .put("nested", JSONObject().put("password", privateData))
        for (advanced in listOf(false, true)) {
            val output = ByteArrayOutputStream()
            DiagnosticReport.write(output, listOf(session), "1.7.1", 8, "Model Android 16", "system: available",
                "libarc_native.so", advanced) {
                sequenceOf(privateData, "123 Error pid=42 tid=1 dlopen $privateData",
                    "CHECKPOINT first_audio_received_ok", JSONObject().put("tag", "Startup")
                        .put("message", "content_access_begin $privateData").toString())
            }
            val contents = mutableMapOf<String, String>()
            ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    contents[entry.name] = String(zip.readBytes(), Charsets.UTF_8)
                }
            }
            assertEquals(if (advanced) setOf("report.txt", "logs.txt", "frames.txt") else
                setOf("report.txt", "logs.txt"), contents.keys)
            for (text in contents.values) {
                for (marker in listOf("privateFixture", "HiddenTitle", "content:", "/storage", "Users", "ssid", "password"))
                    assertFalse(marker, marker in text)
            }
            val report = contents.getValue("report.txt")
            for (marker in listOf("1.7.0", "1.7.1", "DeSmuME", "0.9.13", "SIGSEGV", "rom_loaded_ok", "Zero-filled"))
                assertTrue(marker, marker in report)
            assertTrue("content_access_begin" in contents.getValue("logs.txt"))
            assertTrue("Native library load error" in contents.getValue("logs.txt"))
            assertEquals(advanced, "pc abc libc.so" in contents.values.joinToString())
        }
        assertEquals("HiddenTitle", session.getString("gameName"))
    }

    @Test fun malformedHistoryAndPrivateCoreNamesAreNotForwarded() {
        val session = JSONObject().put("core", "/home/user/test.so").put("status", "token=abc")
            .put("nativeInfo", "IDENTITY name=token version=secret extensions=nds")
            .put("exitDescription", "content://private").put("checkpoint", "token=secret")
        val text = DiagnosticReport.session(session).toString()
        assertFalse(listOf("user", "token", "secret", "private").any { it in text })
    }
}
