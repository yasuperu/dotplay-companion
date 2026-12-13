package app.dotplay.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

/** Screen text as the Nintendo Store app (3.4.2, Dutch) shows it, read from a Pixel on 12 Dec 2026. */
class NintendoWeekTest {
    private val today = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 12, 20, 52) }

    @Test fun pastWeek() {
        val texts = listOf("Alle", "Afgelopen week", "12", "Za", "Pikmin 3 Deluxe", "2 u 0 min.", "11", "Vr", "Niet gespeeld",
            "10", "Do", "Super Mario Odyssey™", "45 min.", "Mario Kart 8 Deluxe", "1 u 5 min.", "9", "Wo", "Niet gespeeld",
            "8", "Di", "Niet gespeeld", "7", "Ma", "Tetris® 99", "Minder dan 1 min.", "6", "Zo", "Niet gespeeld", "Speelactiviteit")
        assertEquals(
            mapOf(
                "2026-12-12" to mapOf("Pikmin 3 Deluxe" to 120),
                "2026-12-11" to emptyMap(),
                "2026-12-10" to mapOf("Super Mario Odyssey" to 45, "Mario Kart 8 Deluxe" to 65),
                "2026-12-09" to emptyMap(),
                "2026-12-08" to emptyMap(),
                "2026-12-07" to mapOf("Tetris 99" to 0),
                "2026-12-06" to emptyMap(),
            ),
            NintendoWeek.parse(texts, today))
    }

    @Test fun pastWeekAcrossAMonth() {
        val jan2 = Calendar.getInstance().apply { set(2027, Calendar.JANUARY, 2, 10, 0) }
        assertEquals(mapOf("2026-12-30" to mapOf("Pikmin 3 Deluxe" to 30)),
            NintendoWeek.parse(listOf("Past week", "30", "Wed", "Pikmin 3 Deluxe", "30 min."), jan2))
    }

    @Test fun otherScreensAreIgnored() {
        assertNull(NintendoWeek.parse(listOf("Speelactiviteit", "Recentst gespeeld"), today))
        assertNull(NintendoWeek.parseTotal(listOf("Alle", "Afgelopen week", "12", "Za")))
    }

    @Test fun gameTotal() {
        val texts = listOf("Mario Kart 8 Deluxe", "Speeltijd", "80", "u of meer", "Meer informatie", "Voor het eerst gespeeld",
            "09-​03-​2021", "Voor het laatst gespeeld", "28-​11-​2025", "Dagen gespeeld", "79 d",
            "Meest recent gesynchroniseerd: 29-​11-​2025")
        assertEquals(NintendoWeek.Total("Mario Kart 8 Deluxe", 80 * 60, "2025-11-28", "2021-03-09", 79), NintendoWeek.parseTotal(texts))
    }

    @Test fun demos() {
        listOf("Tools Up! Demo", "Gamestudio (demoversie)", "DEMOVERSION", "WHAT THE GOLF? DEMO", "DRAGON QUEST BUILDERS 2 JUMBO DEMO",
            "Monster Hunter Rise Demo Version2").forEach { assertEquals(it, true, NintendoWeek.isDemo(it)) }
        listOf("Mario Kart 8 Deluxe", "Demon's Tilt", "Pikmin 3 Deluxe", "Pokémon Shield").forEach { assertEquals(it, false, NintendoWeek.isDemo(it)) }
    }

    @Test fun shortTime() {
        val texts = listOf("Grand Theft Auto III – The Definitive Edition", "Speeltijd", "Korte tijd", "Meer informatie", "Voor het eerst gespeeld",
            "08-\u200B10-\u200B2023", "Voor het laatst gespeeld", "08-\u200B10-\u200B2023", "Dagen gespeeld", "1 d")
        assertEquals(NintendoWeek.Total("Grand Theft Auto III – The Definitive Edition", 30, "2023-10-08", "2023-10-08", 1), NintendoWeek.parseTotal(texts))
    }
}
