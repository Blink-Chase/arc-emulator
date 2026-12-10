package com.blinkchase.arc

import org.junit.Assert.*
import org.junit.Test

class ArtworkRemainingGamesTest {
    @Test fun knownN64RetailIdentitiesRankRealCatalogueVariants() {
        val alternatives = mapOf(
            "Banjo-Kazooie" to "Banjo-Kazooie (Europe) (En,Fr,De)",
            "Conker's Bad Fur Day" to "Conker's Bad Fur Day (Europe)",
            "Donkey Kong 64" to "Donkey Kong 64 (Europe) (En,Fr,De,Es)",
            "Doom 64" to "Doom 64 (Japan)", "F-Zero X" to "F-Zero X (Japan)",
            "Perfect Dark" to "Perfect Dark (Europe) (En,Fr,De,Es,It)",
            "Pokemon Stadium 2" to "Pokemon Stadium 2 (France)",
            "Resident Evil 2" to "Resident Evil 2 (Europe) (En,Fr)",
            "Star Fox 64" to "Lylatwars (Europe) (En,Fr,De)"
        )
        for ((title, alternative) in alternatives) {
            val usa = "$title (USA)"
            val index = ArtworkIndex(listOf(usa, alternative, "$title (USA) (Beta)", "$title 2 (USA)")
                .map { ArtworkEntry(it, "$it.png") })
            val unknown = index.matchN64(requireNotNull(n64ArtworkRelease(listOf(title), null)))
            assertEquals(listOf(usa, alternative), unknown.choices)
            val region = artworkTitle(alternative).region.single()
            val regional = index.matchN64(requireNotNull(n64ArtworkRelease(listOf(title), N64ArtworkHeader(region, null))))
            assertEquals(alternative, regional.choices.first())
            assertTrue(regional.confidence!!.contains("requested region"))
        }
        assertNull(n64ArtworkRelease(listOf("Perfect Dark (USA) (Debug Version)", "Perfect Dark"), null))
        assertNull(n64ArtworkRelease(listOf("Pokemon Stadium", "Pokemon Stadium 2"), null))
        val us = "Doom 64 (USA) (Rev 1)"
        val index = ArtworkIndex(listOf(us, "Doom 64 (USA)").map { ArtworkEntry(it, "$it.png") })
        assertEquals(us, index.matchN64(requireNotNull(n64ArtworkRelease(listOf("Doom 64"), N64ArtworkHeader("us", "rev1")))).choices.first())
        assertTrue(index.matchN64(requireNotNull(n64ArtworkRelease(listOf("Doom 64 (Japan)"), null)))
            .confidence!!.contains("regional fallback"))
    }

    @Test fun n64HeaderWorksInAllThreeByteOrders() {
        val header = ByteArray(64)
        byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40).copyInto(header)
        header[62] = 'E'.code.toByte()
        header[63] = 1
        for (order in listOf(0, 1, 3)) {
            val raw = ByteArray(64) { header[it xor order] }
            assertEquals(N64ArtworkHeader("us", "rev1"), readN64ArtworkHeader(raw.inputStream()))
        }
        assertNull(readN64ArtworkHeader(ByteArray(5).inputStream()))
    }

    @Test fun otherDeviceFixturesKeepVerifiedReleaseBoundaries() {
        fun names(name: String, platform: Platform) = artworkNames(GameFile(name = name, path = "/fixture", platform = platform))
        val worms = names("WormsDC", Platform.AMIGA)
        assertEquals(worms, names("Worms - The Director's Cut (1996)(Team 17)(AGA)", Platform.AMIGA))
        assertEquals("Worms - The Director's Cut (Europe) (AGA)", worms.first())
        assertTrue(names("LASTNINJA", Platform.AMIGA).none { "Ninja 2" in it || "Ninja 3" in it || "Remix" in it })
        assertEquals(libretroSystems[Platform.AMIGA], artworkSystem(GameFile(name = "Bubble Burst (USA, Europe)",
            path = "/fixture", platform = Platform.AMIGA)))
        assertEquals("Ninja Spirit (USA)", names("Ninja Spirit (NA)", Platform.TURBOGRAFX).first())
        val space = names("Space Invaders (1983) (CCE) (C-820)", Platform.ATARI)
        val index = ArtworkIndex(listOf(ArtworkEntry(0, "Space Invaders (USA).png")))
        assertEquals(listOf(0), index.match(space, exactOnly = true).choices)
        assertEquals("beatmania for WonderSwan (Japan)",
            names("Beatmania (1999-04-28)(Konami)[SWJ-KNM001]", Platform.WONDERSWAN).first())
    }
}
