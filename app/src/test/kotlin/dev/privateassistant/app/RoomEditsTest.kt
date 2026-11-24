package dev.privateassistant.app

import dev.privateassistant.app.ui.OTHER_LIGHTS
import dev.privateassistant.app.ui.RoomEdits
import dev.privateassistant.app.ui.roomsOf
import dev.privateassistant.core.Capability
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.HomeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's own rooms: how Home builds its cards from Casambi groups plus the owner's changes, and how edits are stored. */
class RoomEditsTest {
    private val dim = setOf(Capability.ON_OFF, Capability.DIM)
    private fun light(n: Int, room: String?) = Device("c:unit:$n", "Light $n", DeviceKind.LIGHT, dim, room = room)
    private fun group(n: Int, name: String, vararg members: Int) =
        Device("c:group:$n", name, DeviceKind.LIGHT_GROUP, dim, room = name, memberIds = members.map { "c:unit:$it" })

    /** As Casambi reports it: Kitchen = 1, 2; Living = 3, 4; light 5 in no group. */
    private val reported = listOf(
        light(1, "Kitchen"), light(2, "Kitchen"), light(3, "Living"), light(4, "Living"), light(5, null),
        group(1, "Kitchen", 1, 2), group(2, "Living", 3, 4),
    )
    private fun rooms(cfg: HomeConfig) = roomsOf(cfg.applyTo(reported), cfg.hiddenOnHome).associateBy { it.name }
    private fun l(n: Int) = reported.first { it.id == "c:unit:$n" }

    @Test
    fun withNoChangesHomeIsCasambisGroupsPlusOtherLights() {
        val rooms = roomsOf(reported)
        assertEquals(listOf("Kitchen", "Living", OTHER_LIGHTS), rooms.map { it.name })
        // A room that is exactly a group is switched with one command to the group.
        assertEquals(listOf("c:group:1"), rooms[0].targets)
        assertEquals(listOf("c:unit:5"), rooms[2].targets)
    }

    @Test
    fun aRoomFallsBackToEachLightOnceItNoLongerMatchesItsGroup() {
        // Light 2 moved from Kitchen to Living: neither group may be used, or the group command would switch it in the wrong room.
        val cfg = RoomEdits.move(HomeConfig(), l(2), "Living")
        val rooms = rooms(cfg)
        assertEquals(listOf("c:unit:1"), rooms["Kitchen"]!!.targets)
        assertEquals(listOf("c:unit:2", "c:unit:3", "c:unit:4"), rooms["Living"]!!.targets.sorted())
    }

    @Test
    fun aRenamedGroupRoomStillUsesItsGroup() {
        val cfg = RoomEdits.rename(HomeConfig(roomIcons = mapOf("Kitchen" to "cooking"), defaultRoom = "Kitchen"), reported, "Kitchen", "Cooking")
        val rooms = rooms(cfg)
        assertNull(rooms["Kitchen"])
        assertEquals(listOf("c:group:1"), rooms["Cooking"]!!.targets)
        // The picture and "this tablet is in" follow the new name.
        assertEquals("cooking", cfg.roomIcons["Cooking"])
        assertEquals("Cooking", cfg.defaultRoom)
    }

    @Test
    fun ownRoomsAreMadeFromAnyLightsAndDeletingOneSendsThemBack() {
        var cfg = HomeConfig()
        cfg = RoomEdits.move(cfg, l(3), "Reading")
        cfg = RoomEdits.move(cfg, l(5), "Reading")
        assertEquals(listOf("c:unit:3", "c:unit:5"), rooms(cfg)["Reading"]!!.lights.map { it.id })
        assertTrue(RoomEdits.isOwnRoom(cfg, reported, "Reading"))
        assertFalse(RoomEdits.isOwnRoom(cfg, reported, "Living"))
        assertFalse(RoomEdits.isOwnRoom(cfg, reported, OTHER_LIGHTS))

        cfg = RoomEdits.delete(cfg, "Reading")
        assertEquals(HomeConfig(), cfg)
        assertEquals(listOf("Kitchen", "Living", OTHER_LIGHTS), rooms(cfg).keys.toList())
    }

    @Test
    fun oneLightCanHaveACardOfItsOwn() {
        val cfg = RoomEdits.move(HomeConfig(), l(1), l(1).name)
        assertEquals(listOf("c:unit:1"), rooms(cfg)["Light 1"]!!.targets)
        assertEquals(listOf("c:unit:2"), rooms(cfg)["Kitchen"]!!.targets)
    }

    @Test
    fun takingALightOutSendsItToItsGroupOrToOtherLights() {
        val moved = RoomEdits.move(HomeConfig(), l(1), "Reading")
        // Out of the owner's room: back to its Casambi group, and nothing is left stored.
        assertEquals(HomeConfig(), RoomEdits.takeOut(moved, l(1), "Reading"))
        // Out of its own group's room: to Other lights.
        val out = RoomEdits.takeOut(HomeConfig(), l(1), "Kitchen")
        assertEquals(OTHER_LIGHTS, RoomEdits.roomName(out, l(1)))
        // Moving it back into its group's room forgets the change.
        assertEquals(HomeConfig(), RoomEdits.move(out, l(1), "Kitchen"))
        // A light in no group cannot leave Other lights: there is nowhere for it to go.
        assertFalse(RoomEdits.canTakeOut(HomeConfig(), l(5), OTHER_LIGHTS))
        assertTrue(RoomEdits.canTakeOut(out, l(1), OTHER_LIGHTS))
    }

    @Test
    fun hiddenLightsLeaveTheCardsButStayInTheirRoom() {
        val cfg = RoomEdits.setHidden(HomeConfig(), listOf("c:unit:2"), true)
        val kitchen = rooms(cfg)["Kitchen"]!!
        assertEquals(listOf("c:unit:1"), kitchen.lights.map { it.id })
        // The group would also switch the hidden light, which the card no longer shows.
        assertEquals(listOf("c:unit:1"), kitchen.targets)
        // Hiding every light of a room removes its card.
        val none = RoomEdits.setHidden(cfg, listOf("c:unit:1"), true)
        assertNull(rooms(none)["Kitchen"])
        assertEquals("Kitchen", RoomEdits.roomName(none, l(1)))
        assertEquals(HomeConfig(), RoomEdits.setHidden(none, listOf("c:unit:1", "c:unit:2"), false))
    }
}
