package com.music.spotui.ui

import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.ui.immersive.screens.MixesFeed
import com.music.spotui.ui.immersive.screens.groupMixes
import com.music.spotui.ui.immersive.screens.isMixesShelf
import com.music.spotui.ui.immersive.screens.mixesFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The mixes page's sorting rule (ImmersiveMixesScreen.groupMixes), on Spotify's mix names. */
class MixesGroupingTest {

    private fun playlist(name: String) = HomeItem.Playlist(name = name, imageUrl = "", subtitle = "Made for you", id = "id:$name")

    private val feed = MixesFeed(
        heading = "Your top mixes",
        mixes = listOf(
            playlist("Daily Mix 2"),
            playlist("Chill Mix 2"),
            playlist("Release Radar"),
            playlist("Daily Mix 1"),
            playlist("Discover Weekly"),
            playlist("Chill Mix"),
            playlist("On Repeat"),
            playlist("Feel Good Mix"),
            playlist("Your Top Songs 2025"),
            playlist("Repeat Rewind"),
        ),
    )

    @Test
    fun namedMixesAreTilesInTheirFixedOrder() {
        val sections = groupMixes(feed)
        assertEquals(
            listOf("Discover Weekly", "Release Radar", "On Repeat", "Repeat Rewind"),
            sections.stations.map { it.name },
        )
    }

    @Test
    fun dailyMixesComeNumberedAndUnnamedOnesStillShow() {
        val sections = groupMixes(feed)
        // The numbered mixes in order, then whatever the rule does not know: nothing is dropped.
        assertEquals(listOf("Daily Mix 1", "Daily Mix 2", "Your Top Songs 2025"), sections.yours.map { it.name })
    }

    @Test
    fun moodsAreShelvesHeadedByTheWordsBeforeMix() {
        val sections = groupMixes(feed)
        assertEquals(listOf("chill", "feel good"), sections.moods.map { it.key })
        assertEquals(listOf("Chill", "Feel Good"), sections.moods.map { it.name })
        assertEquals(listOf("Chill Mix", "Chill Mix 2"), sections.moods.first().items.map { it.name })
    }

    @Test
    fun aShelfOfMixNamesIsAMixesShelf() {
        val shelf = HomeSection("Your top mixes", listOf(playlist("Daily Mix 1"), playlist("Discover Weekly")))
        assertTrue(shelf.isMixesShelf())
        assertEquals("Your top mixes", listOf(shelf).mixesFeed()?.heading)
    }

    @Test
    fun shelvesOfOtherPlaylistsOrOfAlbumsAreNot() {
        assertFalse(HomeSection("Recently played", listOf(playlist("Rumours"), playlist("Blonde"))).isMixesShelf())
        val albums = HomeSection(
            "Jump back in",
            listOf(HomeItem.Album(id = "a", name = "Daily Mix 1", imageUrl = "", subtitle = "", artists = "")),
        )
        assertFalse(albums.isMixesShelf())
        assertNull(listOf(albums).mixesFeed())
    }

    @Test
    fun aMixIsListedOnceEvenWhenTwoShelvesCarryIt() {
        val twice = listOf(
            HomeSection("Your top mixes", listOf(playlist("Daily Mix 1"))),
            HomeSection("Made for you", listOf(playlist("Daily Mix 1"), playlist("Discover Weekly"))),
        )
        assertEquals(2, twice.mixesFeed()?.mixes?.size)
        assertEquals("Your top mixes", twice.mixesFeed()?.heading)
    }
}
