package com.blinkchase.arc

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ArtworkUpdateTest {
    private val missed = GameFile(id = 1, name = "Fixture", path = "/game.nds", platform = Platform.DS)

    @Test fun firstLibraryEmissionAndImportTriggerButArtworkAndFavoriteUpdatesDoNot() = runBlocking {
        val imported = missed.copy(id = 2, path = "/other.nds")
        val changes = flowOf(
            listOf(missed),
            listOf(missed.copy(coverUrl = "/art.png", isFavorite = true)),
            listOf(missed, imported),
            listOf(missed, imported.copy(lastPlayed = 55))
        ).artworkLibraryChanges().toList()
        assertEquals(listOf(ArtworkTrigger.LIBRARY, ArtworkTrigger.LIBRARY), changes)
    }

    @Test fun dismissedOperationKeepsProgressEvenWhileResuming() {
        val updates = ArtworkUpdates()
        val id = updates.begin()
        updates.modify(id) { it.copy(total = 42, processed = 24, phase = ArtworkPhase.FALLBACK) }
        assertEquals(57, updates.state.value?.percent)
        updates.dismiss(id)
        updates.modify(id) { it.copy(processed = 42, phase = ArtworkPhase.OFFLINE) }
        assertEquals(42, updates.state.value?.processed)
        assertTrue(updates.state.value!!.dismissed)
        assertEquals(id, updates.begin(resume = true))
        assertTrue(updates.state.value!!.dismissed)
        val next = updates.begin()
        assertNotEquals(id, next)
        assertFalse(updates.state.value!!.dismissed)
        updates.clear(id)
        assertEquals(next, updates.state.value?.id)
    }

    @Test fun confirmedMissAndTemporaryFailureHaveDifferentCooldowns() {
        val miss = ArtworkEvent(ArtworkProvider.GITHUB, ArtworkOutcome.NO_MATCH, 404)
        val auth = ArtworkEvent(ArtworkProvider.SCREENSCRAPER, ArtworkOutcome.AUTH_REQUIRED)
        val offline = ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.OFFLINE)
        val incomplete = ArtworkEvent(ArtworkProvider.GITHUB_CATALOGUE, ArtworkOutcome.NETWORK_FAILURE)
        assertFalse(artworkRetry(listOf(miss, auth)).unavailable)
        assertEquals(ArtworkOutcome.AUTH_REQUIRED, artworkRetry(listOf(miss, auth)).reason)
        assertEquals(0L, artworkRetry(listOf(miss)).afterMs)
        assertFalse(artworkRetry(listOf(miss, incomplete, auth)).unavailable)
        assertEquals(0L, artworkRetry(listOf(offline)).afterMs)
        assertEquals(5 * 60_000L, artworkRetry(listOf(ArtworkEvent(ArtworkProvider.GITHUB_CATALOGUE,
            ArtworkOutcome.RATE_LIMITED, 429))).afterMs)
    }

    @Test fun retryCycleStopsAfterThreeAndOnlyResetsOnAnEligibleAction() {
        var now = 0L
        val cycles = ArtworkRetryCycles { now }
        val failure = artworkRetry(listOf(ArtworkEvent(ArtworkProvider.GITHUB, ArtworkOutcome.NETWORK_FAILURE)))
        val offline = artworkRetry(listOf(ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.OFFLINE)))
        assertNull(cycles.get(missed))
        assertEquals(30_000L, cycles.record(missed, failure, 9)?.nextAt)
        cycles.retain(listOf(missed.copy(isFavorite = true)))
        assertEquals(1, cycles.get(missed)?.attempts)
        now = 30_000
        assertNull(cycles.record(missed, offline, 9))
        assertEquals(1, cycles.get(missed)?.attempts)
        val held = artworkRetry(listOf(ArtworkEvent(ArtworkProvider.GITHUB, ArtworkOutcome.UNAVAILABLE,
            retryAfterMs = 10_000, blocked = true)))
        val parked = missed.copy(id = 2)
        assertEquals(0, cycles.record(parked, held, 9)?.attempts)
        assertEquals(40_000L, cycles.get(parked)?.nextAt)
        assertEquals(90_000L, cycles.record(missed, failure, 9)?.nextAt)
        now = 90_000
        val third = cycles.record(missed, failure, 9)
        assertEquals(3, third?.attempts)
        assertNull(third?.nextAt)
        assertNull(cycles.get(missed.copy(platform = Platform.C64)))
        assertNull(ArtworkRetryCycles { now }.get(missed))
        cycles.reset(manual = true)
        assertNull(cycles.get(missed))
        cycles.record(missed, failure, 9)
        cycles.reset(manual = true)
        assertEquals(1, cycles.get(missed)?.attempts)
    }

    @Test fun providerRateDeadlineSurvivesNewBackoffAndConfigurationChanges() {
        val rates = mutableMapOf<ArtworkProvider, Long>()
        var now = 10_000L
        fun backoff() = ArtworkBackoff({ now }, { rates[it] ?: 0 }, { provider, until -> rates[provider] = until }, { now })
        backoff().response(ArtworkProvider.SCREENSCRAPER, ArtworkHttpResponse(429, retryAfterMs = 80_000))
        val reopened = backoff()
        reopened.clearScreenScraper()
        assertEquals(80_000L, reopened.blocked(ArtworkProvider.SCREENSCRAPER)?.retryAfterMs)
        assertNull(reopened.blocked(ArtworkProvider.GITHUB))
        now = 90_000
        assertNull(reopened.blocked(ArtworkProvider.SCREENSCRAPER))
    }

    @Test fun actualLibraryDumpMetadataSelectsMatchingRetailCover() {
        fun check(platform: Platform, title: String, expected: String, vararg others: String) {
            val game = missed.copy(name = title, platform = platform)
            val result = ArtworkIndex((listOf(expected) + others).map { ArtworkEntry(it, it) }).match(artworkNames(game))
            assertEquals(title, listOf(expected), result.choices)
        }
        check(Platform.N64, "Cruis'n USA (U) (V1.2) [!]", "Cruis'n USA (USA) (Rev 2)",
            "Cruis'n USA (USA) (Rev 1)", "Cruis'n USA (Europe)", "Cruis'n USA 2 (USA)")
        check(Platform.SNES, "Street Fighter II Turbo (V1.0) (E) [!]", "Street Fighter II Turbo (Europe)",
            "Street Fighter II Turbo (Europe) (Rev 1)", "Street Fighter II Turbo (Japan)")
        check(Platform.LYNX, "Battlezone 2000 (1996)", "Battlezone 2000 (USA, Europe)",
            "Battlezone 2000 (1993)(Atari Corp)", "Battlezone (USA, Europe)")
        check(Platform.LYNX, "Pinball Jam (1992)", "Pinball Jam (USA, Europe)", "Pinball Jam 2 (USA, Europe)")
        check(Platform.WONDERSWAN, "Kaze no Klonoa - Moonlight Museum (1999-05-20)(Bandai)[tr en][SWJ-BAN008]",
            "Kaze no Klonoa - Moonlight Museum (Japan)",
            "Kaze no Klonoa - Moonlight Museum (1999-05-20)(Bandai)[SWJ-BAN008]",
            "Kaze no Klonoa - Moonlight Museum (1999-05-20)(Bandai)[t +6 Sekret][SWJ-BAN008]")
        assertFalse(artworkNames(missed.copy(platform = Platform.WONDERSWAN, name = "Unrelated (1999)[SWJ-BAN008]"))
            .any { "Klonoa" in it })
    }

    @Test fun narrowFrameworkFilterKeepsUsefulLevelsAndComponents() {
        assertTrue(DiagnosticPolicy.isRoutineFrameworkLog("I", "VRI[MainActivity]@abcd", "Requested frameRateCategory 6 by android.view.View"))
        assertTrue(DiagnosticPolicy.isRoutineFrameworkLog("Info", "VRI[MainActivity]", "ViewPostIme pointer 1"))
        assertTrue(DiagnosticPolicy.isRoutineFrameworkLog("I", "Kumiho-Kumiho", "getPackageName: com.blinkchase.arc"))
        assertFalse(DiagnosticPolicy.isRoutineFrameworkLog("W", "VRI[MainActivity]", "Requested frameRateCategory 6 by android.view.View"))
        assertFalse(DiagnosticPolicy.isRoutineFrameworkLog("D", "ArcNative", "frameRate sanity check"))
        assertFalse(DiagnosticPolicy.isRoutineFrameworkLog("I", "VRI[MainActivity]", "Surface attached"))
    }

    @Test fun requestAndExportDiagnosticsHideCredentials() {
        val url = "https://api.screenscraper.fr/api2/jeuInfos.php?devid=secretA&devpassword=secretB&ssid=secretC&sspassword=secretD#more"
        assertEquals("https://api.screenscraper.fr/api2/jeuInfos.php", ArtworkTrace.safeUrl(url))
        assertEquals("<manual-artwork-url>", ArtworkTrace.safeUrl("https://example.org/secret-path?token=sensitive"))
        val redacted = DiagnosticPolicy.redact(url)
        for (value in listOf("secretA", "secretB", "secretC", "secretD")) assertFalse(redacted.contains(value))
    }
}
