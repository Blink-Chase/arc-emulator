package com.blinkchase.arc
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RomDirectoryStorageTest {
    @Test fun selectionsPersistAcrossAccessModesAndScanningIsNonDestructive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("rom-directory-test", Context.MODE_PRIVATE)
        val root = File(context.cacheDir, "rom-directory-test").apply { mkdirs() }
        try {
            val first = File(root, "DS Games").apply { mkdirs() }
            val nested = File(first, "Nested").apply { mkdirs() }
            File(first, "First.nds").writeBytes(ByteArray(512))
            File(nested, "Second.nds").writeBytes(ByteArray(512))
            prefs.edit().putInt(MainActivity.KEY_SCAN_MODE, 1)
                .putStringSet(MainActivity.KEY_CUSTOM_PATHS, setOf(first.path, "content://example/tree/retained")).commit()
            RomDirectories.replace(prefs, null, nested.path)
            prefs.edit().putString(RomDirectories.ACCESS_METHOD, "saf").commit()
            val reopened = context.getSharedPreferences("rom-directory-test", Context.MODE_PRIVATE)
            assertEquals(setOf(first.path, nested.path, "content://example/tree/retained"), RomDirectories.configured(reopened).toSet())
            assertEquals(1, RomScanner.scan(first, false).size)
            assertEquals(2, RomScanner.scan(first, true).size)
            assertEquals(2, RomScanner.deduplicate(RomScanner.scan(first) + RomScanner.scan(nested)).size)
            RomDirectories.replace(prefs, nested.path, null)
            assertTrue(File(nested, "Second.nds").exists())
            assertTrue(RomDirectories.configured(prefs).contains("content://example/tree/retained"))
        } finally { prefs.edit().clear().commit(); root.deleteRecursively() }
    }
}
