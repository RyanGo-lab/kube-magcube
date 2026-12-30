package com.kube.magcube.camera

import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.core.model.PuzzleModel
import com.kube.magcube.ui.input.VisibleScanFrame
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class Coexist15RegressionTest {
    private fun sample(rgb: Int): CellSampleResult =
        CellSampleResult(ColorScience.rgbIntToLab(rgb), rgb, 0f, false, 49)

    @Test fun frozenSnapshotKeepsVisibleColorsAndSamplesEvenWithSameCenter() {
        val first = sample(0xf04020)
        val other = sample(0xf0a020)
        val samples = MutableList<CellSampleResult?>(9) { first }
        val colors = MutableList<StickerColor?>(9) { StickerColor.R }
        val edits = mutableMapOf(2 to StickerColor.W)
        val frame = VisibleScanFrame(Face.F, 3L, samples, colors).freeze(edits)
        samples[4] = other
        colors[4] = StickerColor.O
        edits[2] = StickerColor.B
        assertEquals(first, frame.samples[4])
        assertEquals(StickerColor.R, frame.colors[4])
        assertEquals(StickerColor.W, frame.edits[2])
        assertTrue(frame.matches(Face.F, 3L, 9))
        assertFalse(frame.matches(Face.U, 3L, 9))
        assertFalse(frame.matches(Face.F, 4L, 9))
        assertTrue(VisibleScanFrame(Face.R, 4L, List(9) { first }, List(9) { StickerColor.R })
            .freeze(emptyMap()).matches(Face.R, 4L, 9))
    }

    @Test fun dimCompensationImprovesBrightnessWithoutChangingStoredRawSamples() {
        val dark = sample(0x622014)
        val original = List(9) { dark }
        val corrected = ColorScience.recoverShadow(original)
        assertTrue(corrected[4]!!.lab.l > dark.lab.l)
        assertEquals(dark, original[4])
        val bright = List(9) { sample(0xef4523) }
        assertEquals(bright, ColorScience.recoverShadow(bright))
        val black = List(9) { sample(0x050403) }
        assertEquals(black, ColorScience.recoverShadow(black))
    }

    @Test fun suspiciousCenterCannotPoisonNextFacePalette() {
        val palette = ColorScience.stickerlessReferenceLabPalette()
        val orange = sample(ColorScience.labToRgbInt(palette.getValue(StickerColor.O)))
        val learned = LabColorResolver.buildLivePaletteFromLockedCenters(
            PuzzleId.CUBE_3X3, palette, setOf(Face.U),
            mapOf(Face.U to List(9) { orange }), mapOf(Face.U to List(9) { StickerColor.R }))
        assertEquals(palette, learned)
    }

    @Test fun solvedSixPureFacesPassFinalAuditInNormalAndDimLight() {
        val pid = PuzzleId.CUBE_3X3
        val truth = PuzzleModel(pid).exportStandardState()
        val palette = ColorScience.stickerlessReferenceLabPalette()
        for (gain in listOf(1.0, 0.52)) {
            val raw = Face.STANDARD_ORDER.associateWith { face ->
                val rgb = ColorScience.labToRgbInt(palette.getValue(face.defaultColor))
                fun channel(shift: Int) = (((rgb ushr shift) and 255)*gain).roundToInt()
                val value = (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
                List(9) { sample(value) }
            }
            val audit = LabColorResolver.auditScannedCube(pid, raw, palette)
            assertTrue("gain=" + gain + ": " + audit.diagnosis?.summary, audit.passed)
            assertEquals(truth, audit.resolvedState)
        }
    }
}
