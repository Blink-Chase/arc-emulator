package com.blinkchase.arc

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArtworkLiveProviderTest {
    @Test fun ahoyLastNinjaThroughProductionClient() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("arcLiveAhoy") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "ahoy-live-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val archive = File(root, "LASTNINJ_09747_01.zip")
            java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("LASTNINJ.T64"))
                zip.write("C64 tape image file".toByteArray()); zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("VERSION.NFO"))
                zip.write("""Filename: LASTNINJ_09747_01.zip
                    |Unique-ID: 9747
                    |Name: Last Ninja, The
                    |Published: 1986 Ahoy!/Ion International, Inc.
                    |Coding: Cleveland M. Blakemore""".trimMargin().toByteArray())
                zip.closeEntry()
            }
            val game = GameFile(name = "LASTNINJA", path = archive.path, platform = Platform.C64)
            val store = ArtworkStore(File(root, "artwork"))
            val lookup = ArtworkLookup(ArtworkHttpClient(), store, { System.nanoTime() / 1_000_000 })
            ArtworkTrace.advanced = true
            val result = withContext(ArtworkTrace("ahoy-live")) { lookup.find(game, null) }
            val image = result.artwork
            Log.i("ArcArtworkLive", "Ahoy results=${result.events} selected=${image?.source} type=${image?.type}")
            assertTrue(result.events.any { it.provider == ArtworkProvider.ORIGINAL })
            assertTrue(result.events.any { it.provider == ArtworkProvider.GITHUB || it.provider == ArtworkProvider.GITHUB_CATALOGUE })
            if (image != null) {
                assertTrue(store.valid(File(image.reference)))
                assertTrue(image.source!!.toHttpUrl().pathSegments.last().let(::artworkStem) in ahoyNinjaArtworkNames)
            }
        } finally { ArtworkTrace.advanced = false; root.deleteRecursively() }
    }

    @Test fun unresolvedSamsungArtworkThroughProductionClient() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("arcLiveRemaining") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "artwork-live-${UUID.randomUUID()}")
        val missing = listOf(Triple(Platform.AMIGA, "Bubble Burst (USA, Europe)", "zip"),
            Triple(Platform.AMIGA, "LASTNINJA", "lha"))
        val expected = listOf("Banjo-Kazooie", "Conker's Bad Fur Day", "Donkey Kong 64", "Doom 64", "F-Zero X",
            "Perfect Dark", "Pokemon Stadium 2", "Resident Evil 2", "Star Fox 64").map { Triple(Platform.N64, it, "z64") } +
            listOf(Triple(Platform.AMIGA, "Worms - The Director's Cut (1996)(Team 17)(AGA)", "lha"),
                Triple(Platform.AMIGA, "WormsDC", "lha"), Triple(Platform.TURBOGRAFX, "Ninja Spirit (NA)", "pce"),
                Triple(Platform.WONDERSWAN, "Beatmania (1999-04-28)(Konami)[SWJ-KNM001]", "ws"),
                Triple(Platform.C64, "Bubble Burst (USA, Europe)", "crt"),
                Triple(Platform.ATARI, "Space Invaders (1983) (CCE) (C-820)", "a26")) +
            listOf("Banjo-Kazooie", "Doom 64", "Perfect Dark", "Resident Evil 2", "Star Fox 64")
                .map { Triple(Platform.N64, "$it (USA) (Rev 1)", "z64") }
        try {
            ArtworkTrace.advanced = true
            val store = ArtworkStore(root)
            val lookup = ArtworkLookup(ArtworkHttpClient(), store, { System.nanoTime() / 1_000_000 })
            val failures = mutableListOf<String>()
            for ((i, fixture) in (expected + missing).withIndex()) {
                val (platform, name, extension) = fixture
                val result = withContext(ArtworkTrace("s26/$i")) {
                    lookup.find(GameFile(name = name, path = "/fixture/$name.$extension", platform = platform), null)
                }
                val image = result.artwork
                val valid = image != null && image.type == primaryLibretroArtwork && store.valid(File(image.reference))
                val file = image?.source?.toHttpUrl()?.pathSegments?.lastOrNull()
                Log.i("ArcArtworkLive", "$name | $file | ${result.events.joinToString { "${it.provider}/${it.outcome}/${it.status}" }}")
                if (valid != (fixture in expected)) failures += "$name cover=$file"
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        } finally { ArtworkTrace.advanced = false; root.deleteRecursively() }
    }

    @Test fun representativeCommercialArtworkThroughProductionClient() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("arcLiveArtwork") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "artwork-live-${UUID.randomUUID()}")
        val fixtures = listOf(
            Triple(Platform.DS, "Pokemon - White Version (USA, Europe) (NDSi Enhanced)", "nds"),
            Triple(Platform.PS1, "Gran Turismo (USA)", "chd"),
            Triple(Platform.PS2, "Gran Turismo 4 [SCUS-97328]", "iso"),
            Triple(Platform.GBA, "Pokemon - FireRed Version (USA, Europe) (Rev 1)", "gba"),
            Triple(Platform.GAMECUBE, "Mario Kart - Double Dash!! (USA)", "rvz"),
            Triple(Platform.WII, "Mario Kart Wii (USA) (En,Fr,Es)", "rvz"),
            Triple(Platform.AMIGA, "AfterBurner_v1.0_88_0095", "lha"),
            Triple(Platform.TURBOGRAFX, "Bonk 3 - Bonk's Big Adventure (USA)", "pce"),
            Triple(Platform.WONDERSWAN, "Final Fantasy (Japan)", "wsc"),
            Triple(Platform.LYNX, "Battlezone 2000 (1996)", "lnx"),
            Triple(Platform.N64, "Cruis'n USA (U) (V1.2) [!]", "z64"),
            Triple(Platform.WONDERSWAN, "Kaze no Klonoa - Moonlight Museum (1999-05-20)(Bandai)[tr en][SWJ-BAN008]", "ws"),
            Triple(Platform.LYNX, "Pinball Jam (1992)", "lnx"),
            Triple(Platform.SNES, "Street Fighter II Turbo (V1.0) (E) [!]", "sfc"),
            Triple(Platform.AMIGA, "AfterBurner88", "lha"),
            Triple(Platform.AMIGA, "AfterBurner89", "lha"),
            Triple(Platform.SATURN, "Sega Rally Championship (USA)", "chd"),
            Triple(Platform.SATURN, "Sega Touring Car Championship (USA)", "chd")
        )
        try {
            ArtworkTrace.advanced = true
            val store = ArtworkStore(root)
            val transport = ArtworkHttpClient()
            val http = object : ArtworkHttp {
                override suspend fun get(url: String, destination: File, maxBytes: Long, allowedHosts: Set<String>,
                    headers: Map<String, String>): ArtworkHttpResponse = try {
                    transport.get(url, destination, maxBytes, allowedHosts, headers)
                } catch (e: IOException) {
                    Log.i("ArcArtworkLive", "${url.toHttpUrl().host}: ${e.javaClass.simpleName}" +
                        (e.cause?.javaClass?.simpleName?.let { " ($it)" } ?: ""))
                    throw e
                }
            }
            val lookup = ArtworkLookup(http, store, { System.nanoTime() / 1_000_000 })
            val failures = mutableListOf<String>()
            val goodToolsOnly = InstrumentationRegistry.getArguments().getString("arcLiveGoodToolsOnly") == "true"
            val releaseOnly = InstrumentationRegistry.getArguments().getString("arcLiveReleaseOnly") == "true"
            for ((i, fixture) in fixtures.withIndex()) {
                val (platform, name, extension) = fixture
                if (goodToolsOnly && "[!]" !in name) continue
                if (releaseOnly && i !in setOf(2, 9, 10, 11, 12, 13, 14, 15, 16, 17)) continue
                val result = withContext(ArtworkTrace("live/${platform.name}/$i")) {
                    lookup.find(GameFile(name = name, path = "/fixture/$name.$extension", platform = platform), null)
                }
                val image = result.artwork
                val outcomes = result.events.joinToString { "${it.provider}/${it.outcome}/${it.status ?: "-"}" }
                val valid = image != null && image.type == primaryLibretroArtwork && store.valid(File(image.reference))
                val file = image?.source?.toHttpUrl()?.pathSegments?.lastOrNull()
                if (name == "AfterBurner88" && file !in setOf("After Burner.png", "Afterburner.png")) {
                    failures += "$name resolved to $file"
                }
                if (name == "AfterBurner89" && file in setOf("After Burner.png", "Afterburner.png")) {
                    failures += "$name incorrectly resolved to the 1988 cover"
                }
                Log.i("ArcArtworkLive", "$name | $platform | ${if (valid) image.provider else "failed"} | $file ($outcomes)")
                if (!valid) failures += "$platform ($outcomes)"
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        } finally { ArtworkTrace.advanced = false; root.deleteRecursively() }
    }
}
