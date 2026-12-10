package rts

import TestUtils
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import rts.editor.DefBuf
import rts.editor.EditorMesh
import rts.editor.EditorModel
import rts.editor.NpcDef
import rts.game.BuildingKind
import rts.game.BuildingLooks
import rts.game.BuildingLooks.Look
import rts.game.BuildingLooks.LookPart
import rts.game.BuildingLooks.Role
import rts.game.God
import rts.game.RtsContent
import rts.game.UnitKind
import java.nio.file.Files

class RtsEditorTests {
    companion object {
        init { TestUtils.preTestSetup() }
    }

    @AfterEach fun reset() {
        RtsContent.folder = Files.createTempDirectory("rts-content-empty").toFile()
        RtsContent.load()
        BuildingLooks.clearCaches()
    }

    @Test fun everyUnitModelDecodes() {
        for (kind in UnitKind.values()) for (god in God.values()) {
            val def = NpcDef.load(kind.npcId(god))!!
            val model = def.bodyModel()
            Assertions.assertNotNull(model, "$kind for $god has a body")
            Assertions.assertTrue(model!!.triangleCount > 50, "$kind for $god has a real model")
        }
    }

    @Test fun everyBuildingPieceHasAModel() {
        for (kind in BuildingKind.values()) for (god in God.values()) {
            val look = BuildingLooks.finished(kind, god, 1)
            val mesh = EditorMesh()
            var drawn = 0
            for (p in look.parts) if (EditorMesh.addLoc(mesh, p.id, p.type, p.rotation, p.dx, p.dy, p.z)) drawn++
            Assertions.assertTrue(drawn >= look.parts.size * 9 / 10, "$kind for $god: $drawn of ${look.parts.size} pieces drawn")
            Assertions.assertTrue(mesh.triangles > 100)
        }
    }

    @Test fun npcOverrideReachesTheClientFormat() {
        val o = RtsContent.NpcOverride(name = "Holy warrior", models = intArrayOf(8381, 284), recolors = listOf(intArrayOf(8741, 960)), resizeX = 160, resizeY = 140, size = 2, combatLevel = 90)
        val def = NpcDef.load(6255)!!
        def.decode(DefBuf(o.encode()))
        Assertions.assertEquals("Holy warrior", def.name)
        Assertions.assertArrayEquals(intArrayOf(8381, 284), def.models)
        Assertions.assertArrayEquals(intArrayOf(8741), def.recolorFrom)
        Assertions.assertArrayEquals(intArrayOf(960), def.recolorTo)
        Assertions.assertEquals(160, def.resizeX)
        Assertions.assertEquals(140, def.resizeY)
        Assertions.assertEquals(2, def.size)
        Assertions.assertEquals(90, def.combatLevel)
        // Fields the override leaves alone keep the cache's value.
        Assertions.assertEquals(NpcDef.load(6255)!!.renderAnim, def.renderAnim)
    }

    @Test fun savedContentIsUsedByTheGame() {
        val dir = Files.createTempDirectory("rts-content").toFile()
        RtsContent.folder = dir
        RtsContent.load()
        val look = Look(9, 9, listOf(LookPart(362, 4, 4, 0, 10, 0, Role.YARD), LookPart(1602, 2, 2, 0, 0, 1, Role.WALL)))
        RtsContent.looks[RtsContent.lookKey("HOUSE", God.SARADOMIN, 2)] = look
        RtsContent.footprints["HOUSE"] = 9 to 9
        RtsContent.units["WARRIOR"] = hashMapOf(God.ZAMORAK to 6255)
        RtsContent.npcs[6255] = RtsContent.NpcOverride(name = "Holy warrior", recolors = listOf(intArrayOf(1, 2)))
        RtsContent.save()

        RtsContent.npcs.clear(); RtsContent.looks.clear(); RtsContent.units.clear()
        RtsContent.load()
        BuildingLooks.clearCaches()
        val loaded = BuildingLooks.finished(BuildingKind.HOUSE, God.SARADOMIN, 2)
        Assertions.assertEquals(look.parts, loaded.parts)
        Assertions.assertEquals(6255, UnitKind.WARRIOR.npcId(God.ZAMORAK))
        Assertions.assertEquals(6255, UnitKind.WARRIOR.npcId(God.SARADOMIN))
        Assertions.assertEquals("Holy warrior", RtsContent.npcOverrides()[6255]?.name)
        Assertions.assertArrayEquals(intArrayOf(1, 2), RtsContent.npcOverrides()[6255]?.recolors?.first())
        // Stages and damage come from the edited look.
        val site = BuildingLooks.parts(BuildingKind.HOUSE, God.SARADOMIN, 2, 0, BuildingLooks.State(3, 0))
        Assertions.assertTrue(site.any { it.id == 1602 })
        Assertions.assertTrue(site.any { it.role == Role.SCAFFOLD })
    }

    @Test fun editorModelsMatchTheCache() {
        // A model the client draws: vertices and triangles in range.
        val m = EditorModel.load(8381)!!
        Assertions.assertTrue(m.vertexCount > 0 && m.triangleCount > 0)
        for (t in 0 until m.triangleCount) {
            Assertions.assertTrue(m.ta[t] in 0 until m.vertexCount && m.tb[t] in 0 until m.vertexCount && m.tc[t] in 0 until m.vertexCount)
        }
    }
}
