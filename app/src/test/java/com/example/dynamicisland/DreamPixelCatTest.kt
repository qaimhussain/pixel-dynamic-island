package com.example.dynamicisland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DreamPixelCatTest {

    @Test
    fun allActionsHaveMultiFrameCountsAndExact32By24NoOrangeOrPinkOnMale() {
        val actions = dreamCatAllActionsForTest()
        for ((actionName, frames) in actions) {
            val minFrames = if (actionName == "BOX") 6 else 8
            assertTrue("$actionName should have >= $minFrames frames (got ${frames.size})", frames.size in minFrames..10)
            frames.forEachIndexed { frameIdx, grid ->
                assertEquals("$actionName[$frameIdx] row count", DREAM_CAT_SPRITE_H, grid.size)
                grid.forEachIndexed { rowIdx, row ->
                    assertEquals("$actionName[$frameIdx] row $rowIdx length", DREAM_CAT_SPRITE_W, row.length)
                    assertFalse(
                        "$actionName[$frameIdx] row $rowIdx must not contain orange pixels",
                        row.contains('O') || row.contains('F')
                    )
                    assertFalse(
                        "$actionName[$frameIdx] row $rowIdx must not contain pink bow tie on male cat",
                        row.contains('P') || row.contains('K')
                    )
                }
            }
        }
    }

    @Test
    fun femaleFramesContainPinkBowTieAndNoOrange() {
        val samples = dreamCatFemaleSampleFramesForTest()
        for ((name, grid) in samples) {
            assertEquals("$name row count", DREAM_CAT_SPRITE_H, grid.size)
            val joined = grid.joinToString("")
            assertTrue("$name must contain pink bow tie P", joined.contains('P'))
            assertTrue("$name must contain pink bow knot K", joined.contains('K'))
            assertFalse("$name must not contain orange", joined.contains('O') || joined.contains('F'))
        }
    }

    @Test
    fun allNonFishPropsAreRectangularAndContainNoOrange() {
        val props = dreamCatNonFishPropsForTest()
        for ((name, grid) in props) {
            assertTrue("$name must not be empty", grid.isNotEmpty())
            val expectedWidth = grid[0].length
            grid.forEachIndexed { rowIdx, row ->
                assertEquals("$name row $rowIdx width mismatch", expectedWidth, row.length)
                assertFalse(
                    "$name row $rowIdx must not contain orange pixels",
                    row.contains('O') || row.contains('F')
                )
            }
        }
    }

    @Test
    fun sceneSelectionNeverRepeatsAndUsesCalm15To20sDuration() {
        val rng = Random(42)
        var current = DreamCatScene.BALL
        repeat(200) {
            val next = pickNextDreamScene(
                current = current,
                elapsedMs = 60_000f,
                lastSleepEndMs = 0f,
                rng = rng,
            )
            assertNotEquals("Must not repeat $current back to back", current, next)
            assertNotEquals("Must not sleep before 3-min cooldown", DreamCatScene.SLEEP, next)
            current = next
        }

        assertEquals(10f, dreamSceneDurationForTest(DreamCatScene.SLEEP, rng), 0.001f)
        repeat(50) {
            val dur = dreamSceneDurationForTest(DreamCatScene.STRETCH, rng)
            assertTrue("Calm scene duration should be 15..20s (got $dur)", dur in 15f..20f)
        }
    }
}
