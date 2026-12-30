package com.kube.magcube.ui.input

import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.StickerColor

internal data class VisibleScanFrame(
    val face: Face,
    val generation: Long,
    val samples: List<CellSampleResult?>,
    val colors: List<StickerColor?>
) {
    fun freeze(edits: Map<Int, StickerColor>) =
        FrozenScanFrame(face, generation, samples.toList(), colors.toList(), edits.toMap())
}

internal data class FrozenScanFrame(
    val face: Face,
    val generation: Long,
    val samples: List<CellSampleResult?>,
    val colors: List<StickerColor?>,
    val edits: Map<Int, StickerColor>
) {
    fun matches(target: Face, currentGeneration: Long, size: Int) =
        face == target && generation == currentGeneration &&
            samples.size == size && samples.any { it != null } && colors.size == size
}
