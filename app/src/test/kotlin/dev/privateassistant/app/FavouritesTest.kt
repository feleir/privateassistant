package dev.privateassistant.app

import dev.privateassistant.app.ui.Favourites
import org.junit.Assert.assertEquals
import org.junit.Test

class FavouritesTest {
    @Test
    fun addRemoveMoveAndPrune() {
        var list = emptyList<String>()
        list = Favourites.add(list, "a/A")
        list = Favourites.add(list, "b/B")
        list = Favourites.add(list, "c/C")
        list = Favourites.add(list, "a/A")
        assertEquals(listOf("a/A", "b/B", "c/C"), list)
        assertEquals(listOf("b/B", "a/A", "c/C"), Favourites.move(list, "b/B", -1))
        assertEquals(listOf("a/A", "c/C", "b/B"), Favourites.move(list, "b/B", 1))
        assertEquals(list, Favourites.move(list, "a/A", -1))
        assertEquals(list, Favourites.move(list, "c/C", 1))
        assertEquals(listOf("a/A", "c/C"), Favourites.remove(list, "b/B"))
        assertEquals(listOf("a/A", "c/C"), Favourites.present(list, setOf("a/A", "c/C", "z/Z")))
    }

    @Test
    fun stopsAtTheMaximum() {
        var list = emptyList<String>()
        for (i in 1..15) list = Favourites.add(list, "p$i/A")
        assertEquals(Favourites.MAX, list.size)
    }
}
