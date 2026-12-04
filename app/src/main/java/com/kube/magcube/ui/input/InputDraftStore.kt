package com.kube.magcube.ui.input

import android.content.SharedPreferences
import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.CellPixelSampler
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.LabAuditResult
import com.kube.magcube.camera.LabColor
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.camera.ScanRouteGuide
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StandardCubeState
import com.kube.magcube.core.model.StickerColor
import org.json.JSONArray
import org.json.JSONObject

enum class InputMode(val id: String, val label: String) {
    CAMERA("camera", "照相机"),
    MODEL_3D("model", "型号"),
    NET_2D("net", "折纸");

    companion object {
        fun fromId(id: String?): InputMode = entries.firstOrNull { it.id == id } ?: CAMERA
    }
}

/**
 * 撤销栈快照（轻量值对象）。
 */
data class DraftUndoSnapshot(
    val faces: Map<Face, List<StickerColor?>>,
    val rawSamples: Map<Face, List<CellSampleResult?>>,
    val manualEditedCells: Set<CellKey>,
    val scannedFaces: Set<Face>,
    val activeScanFace: Face,
    val selectedCell: CellKey
)

/**
 * 「照相机 / 型号 / 折纸」三模唯一共享录入草稿状态。
 */
data class InputDraftState(
    val puzzleId: PuzzleId = PuzzleId.CUBE_3X3,
    val activeMode: InputMode = InputMode.CAMERA,
    val faces: Map<Face, List<StickerColor?>> = defaultFaces(PuzzleId.CUBE_3X3),
    val rawSamples: Map<Face, List<CellSampleResult?>> = emptyRawSamples(PuzzleId.CUBE_3X3),
    val manualEditedCells: Set<CellKey> = emptySet(),
    val scannedFaces: Set<Face> = emptySet(),
    val activeScanFace: Face = ScanRouteGuide.FIRST_FACE,
    val selectedCell: CellKey = firstEditableCell(PuzzleId.CUBE_3X3),
    val activePaintColor: StickerColor = StickerColor.W,
    val undoStack: List<DraftUndoSnapshot> = emptyList(),
    val auditResult: LabAuditResult? = null,
    val isAuditing: Boolean = false,
    val wbLocked: Boolean = false
) {
    val totalEditableCells: Int
        get() = Face.STANDARD_ORDER.sumOf { f ->
            val (r, c) = puzzleId.faceDims(f)
            if (puzzleId.isVoid) 8 else r * c
        }

    val filledCellCount: Int
        get() {
            var n = 0
            for (f in Face.STANDARD_ORDER) {
                val (rows, cols) = puzzleId.faceDims(f)
                val list = faces[f] ?: continue
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        if (LabColorResolver.isVoidCenter(puzzleId, r, c)) continue
                        if (list.getOrNull(r * cols + c) != null) n++
                    }
                }
            }
            return n
        }

    val isAllFilled: Boolean
        get() = filledCellCount >= totalEditableCells

    val hasAnyScannedLab: Boolean
        get() = rawSamples.values.any { list -> list.any { it != null } }

    fun toStandardCubeState(): StandardCubeState = StandardCubeState(puzzleId, faces)

    fun colorCounts(): Map<StickerColor, Int> {
        val map = LinkedHashMap<StickerColor, Int>(6)
        for (c in StickerColor.entries) map[c] = 0
        for (f in Face.STANDARD_ORDER) {
            val (rows, cols) = puzzleId.faceDims(f)
            val list = faces[f] ?: continue
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (LabColorResolver.isVoidCenter(puzzleId, r, c)) continue
                    val col = list.getOrNull(r * cols + c) ?: continue
                    map[col] = (map[col] ?: 0) + 1
                }
            }
        }
        return map
    }

    fun isFaceComplete(face: Face): Boolean {
        val (rows, cols) = puzzleId.faceDims(face)
        val list = faces[face] ?: return false
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (LabColorResolver.isVoidCenter(puzzleId, r, c)) continue
                if (list.getOrNull(r * cols + c) == null) return false
            }
        }
        return true
    }

    fun snapshot(): DraftUndoSnapshot = DraftUndoSnapshot(
        faces = faces.mapValues { it.value.toList() },
        rawSamples = rawSamples.mapValues { it.value.toList() },
        manualEditedCells = manualEditedCells.toSet(),
        scannedFaces = scannedFaces.toSet(),
        activeScanFace = activeScanFace,
        selectedCell = selectedCell
    )

    companion object {
        /**
         * 严格按 6 款魔方真实几何维度初始化草稿：
         * - 3×3 默认预填 6 面标准中心色（仍支持点击修改）
         * - Void 6 面正中心物理挖空为 null 且禁用
         * - 其余 4 款全部为空待填
         */
        fun defaultFaces(puzzleId: PuzzleId): Map<Face, List<StickerColor?>> {
            val map = LinkedHashMap<Face, List<StickerColor?>>(6)
            for (face in Face.STANDARD_ORDER) {
                val (rows, cols) = puzzleId.faceDims(face)
                val list = MutableList<StickerColor?>(rows * cols) { null }
                if (puzzleId == PuzzleId.CUBE_3X3) {
                    list[4] = face.defaultColor
                }
                map[face] = list
            }
            return map
        }

        fun emptyRawSamples(puzzleId: PuzzleId): Map<Face, List<CellSampleResult?>> {
            val map = LinkedHashMap<Face, List<CellSampleResult?>>(6)
            for (face in Face.STANDARD_ORDER) {
                val (rows, cols) = puzzleId.faceDims(face)
                map[face] = List(rows * cols) { null }
            }
            return map
        }

        fun firstEditableCell(puzzleId: PuzzleId): CellKey = CellKey(Face.F, 0, 0)

        /**
         * 填色后自动步进：优先跳向同面下一个未填有效格，本面满则切向下一未填面首个空位。
         */
        fun nextAutoAdvanceCell(
            puzzleId: PuzzleId,
            faces: Map<Face, List<StickerColor?>>,
            current: CellKey
        ): CellKey {
            val route = ScanRouteGuide.ROUTE_ORDER
            val curFaceIdx = route.indexOf(current.face).coerceAtLeast(0)
            val (curRows, curCols) = puzzleId.faceDims(current.face)
            val curFlat = current.row * curCols + current.col

            // 1. 当前面内向后找未填格
            val curList = faces[current.face].orEmpty()
            for (i in (curFlat + 1) until (curRows * curCols)) {
                val r = i / curCols; val c = i % curCols
                if (LabColorResolver.isVoidCenter(puzzleId, r, c)) continue
                if (curList.getOrNull(i) == null) return CellKey(current.face, r, c)
            }
            // 2. 当前面内从头找未填格
            for (i in 0 until curFlat) {
                val r = i / curCols; val c = i % curCols
                if (LabColorResolver.isVoidCenter(puzzleId, r, c)) continue
                if (curList.getOrNull(i) == null) return CellKey(current.face, r, c)
            }
            // 3. 切向后续面的首个未填格
            for (step in 1 until route.size) {
                val f = route[(curFaceIdx + step) % route.size]
                val (rows, cols) = puzzleId.faceDims(f)
                val list = faces[f].orEmpty()
                for (i in 0 until (rows * cols)) {
                    val r = i / cols; val c = i % cols
                    if (LabColorResolver.isVoidCenter(puzzleId, r, c)) continue
                    if (list.getOrNull(i) == null) return CellKey(f, r, c)
                }
            }
            // 4. 全部已填满时顺延至同面下一格方便连续微调
            for (step in 1..(curRows * curCols)) {
                val idx = (curFlat + step) % (curRows * curCols)
                val r = idx / curCols; val c = idx % curCols
                if (!LabColorResolver.isVoidCenter(puzzleId, r, c)) {
                    return CellKey(current.face, r, c)
                }
            }
            return current
        }
    }
}

/**
 * 配色校准与自定义 6 色持久化。
 */
data class ColorPaletteConfig(
    val customHexColors: Map<StickerColor, String> = StickerColor.entries.associateWith { it.defaultHex },
    val calibratedLabs: Map<StickerColor, LabColor> = ColorScience.defaultReferenceLabPalette(),
    val isCameraCalibrated: Boolean = false
)

/**
 * 本地持久化：切后台、进程重建与折叠屏开合自动保存/恢复三模录入草稿与 6 色实拍校准值。
 */
object InputDraftStore {

    private const val KEY_DRAFT_PREFIX = "input_draft_v2_"
    private const val KEY_COLOR_CONFIG = "color_palette_cfg_v2"

    fun saveDraft(prefs: SharedPreferences, draft: InputDraftState) {
        try {
            val root = JSONObject()
            root.put("puzzleId", draft.puzzleId.id)
            root.put("activeMode", draft.activeMode.id)
            root.put("activeScanFace", draft.activeScanFace.symbol.toString())
            root.put("activePaintColor", draft.activePaintColor.code.toString())
            root.put("wbLocked", draft.wbLocked)
            root.put(
                "selectedCell",
                JSONObject().apply {
                    put("f", draft.selectedCell.face.symbol.toString())
                    put("r", draft.selectedCell.row)
                    put("c", draft.selectedCell.col)
                }
            )

            val scannedArr = JSONArray()
            for (f in draft.scannedFaces) scannedArr.put(f.symbol.toString())
            root.put("scannedFaces", scannedArr)

            val manualArr = JSONArray()
            for (k in draft.manualEditedCells) {
                manualArr.put("${k.face.symbol}:${k.row}:${k.col}")
            }
            root.put("manualEdited", manualArr)

            val facesObj = JSONObject()
            val labsObj = JSONObject()
            for (face in Face.STANDARD_ORDER) {
                val list = draft.faces[face].orEmpty()
                val arr = JSONArray()
                for (c in list) arr.put(c?.code?.toString() ?: "")
                facesObj.put(face.symbol.toString(), arr)

                val sList = draft.rawSamples[face].orEmpty()
                val sArr = JSONArray()
                for (s in sList) {
                    if (s == null) {
                        sArr.put(JSONObject.NULL)
                    } else {
                        sArr.put(
                            JSONObject().apply {
                                put("l", s.lab.l)
                                put("a", s.lab.a)
                                put("b", s.lab.b)
                                put("rgb", s.previewRgb)
                                put("ov", s.overexposedRatio.toDouble())
                                put("n", s.sampleCount)
                            }
                        )
                    }
                }
                labsObj.put(face.symbol.toString(), sArr)
            }
            root.put("faces", facesObj)
            root.put("rawSamples", labsObj)

            prefs.edit().putString(KEY_DRAFT_PREFIX + draft.puzzleId.id, root.toString()).apply()
        } catch (_: Throwable) {
        }
    }

    fun loadDraft(prefs: SharedPreferences, puzzleId: PuzzleId): InputDraftState {
        val raw = prefs.getString(KEY_DRAFT_PREFIX + puzzleId.id, null)
            ?: return InputDraftState(
                puzzleId = puzzleId,
                faces = InputDraftState.defaultFaces(puzzleId),
                rawSamples = InputDraftState.emptyRawSamples(puzzleId),
                selectedCell = InputDraftState.firstEditableCell(puzzleId)
            )

        return try {
            val root = JSONObject(raw)
            val mode = InputMode.fromId(root.optString("activeMode", "camera"))
            val scanFace = root.optString("activeScanFace", "F").firstOrNull()?.let { Face.fromChar(it) } ?: Face.F
            val paint = root.optString("activePaintColor", "W").firstOrNull()?.let { StickerColor.fromCode(it) } ?: StickerColor.W
            val wbLocked = root.optBoolean("wbLocked", false)

            val selObj = root.optJSONObject("selectedCell")
            val selFace = selObj?.optString("f")?.firstOrNull()?.let { Face.fromChar(it) } ?: Face.F
            val (sRows, sCols) = puzzleId.faceDims(selFace)
            val selR = (selObj?.optInt("r", 0) ?: 0).coerceIn(0, sRows - 1)
            val selC = (selObj?.optInt("c", 0) ?: 0).coerceIn(0, sCols - 1)
            val selectedCell = if (LabColorResolver.isVoidCenter(puzzleId, selR, selC)) {
                CellKey(selFace, 0, 0)
            } else {
                CellKey(selFace, selR, selC)
            }

            val scanned = LinkedHashSet<Face>()
            val scannedArr = root.optJSONArray("scannedFaces")
            if (scannedArr != null) {
                for (i in 0 until scannedArr.length()) {
                    scannedArr.optString(i).firstOrNull()?.let { Face.fromChar(it) }?.let { scanned.add(it) }
                }
            }

            val manualEdited = LinkedHashSet<CellKey>()
            val manualArr = root.optJSONArray("manualEdited")
            if (manualArr != null) {
                for (i in 0 until manualArr.length()) {
                    val parts = manualArr.optString(i).split(":")
                    if (parts.size == 3) {
                        val f = parts[0].firstOrNull()?.let { Face.fromChar(it) }
                        val r = parts[1].toIntOrNull()
                        val c = parts[2].toIntOrNull()
                        if (f != null && r != null && c != null) manualEdited.add(CellKey(f, r, c))
                    }
                }
            }

            val facesObj = root.optJSONObject("faces")
            val labsObj = root.optJSONObject("rawSamples")
            val faces = LinkedHashMap<Face, List<StickerColor?>>(6)
            val rawSamples = LinkedHashMap<Face, List<CellSampleResult?>>(6)

            for (face in Face.STANDARD_ORDER) {
                val (rows, cols) = puzzleId.faceDims(face)
                val expectedLen = rows * cols
                val fArr = facesObj?.optJSONArray(face.symbol.toString())
                val fList = MutableList<StickerColor?>(expectedLen) { idx ->
                    val r = idx / cols; val c = idx % cols
                    if (LabColorResolver.isVoidCenter(puzzleId, r, c)) {
                        null
                    } else {
                        val code = fArr?.optString(idx, "")?.firstOrNull()
                        val parsed = code?.let { StickerColor.fromCode(it) }
                        parsed ?: if (puzzleId == PuzzleId.CUBE_3X3 && idx == 4) face.defaultColor else null
                    }
                }
                faces[face] = fList

                val lArr = labsObj?.optJSONArray(face.symbol.toString())
                val lList = MutableList<CellSampleResult?>(expectedLen) { idx ->
                    val r = idx / cols; val c = idx % cols
                    if (LabColorResolver.isVoidCenter(puzzleId, r, c)) {
                        null
                    } else {
                        val o = lArr?.optJSONObject(idx)
                        if (o == null) null else {
                            val lab = LabColor(o.optDouble("l", 50.0), o.optDouble("a", 0.0), o.optDouble("b", 0.0))
                            val ov = o.optDouble("ov", 0.0).toFloat()
                            CellSampleResult(
                                lab = lab,
                                previewRgb = o.optInt("rgb", ColorScience.labToRgbInt(lab)),
                                overexposedRatio = ov,
                                isOverexposed = ov > CellPixelSampler.OVEREXPOSE_RATIO_THRESHOLD,
                                sampleCount = o.optInt("n", 49)
                            )
                        }
                    }
                }
                rawSamples[face] = lList
            }

            InputDraftState(
                puzzleId = puzzleId,
                activeMode = mode,
                faces = faces,
                rawSamples = rawSamples,
                manualEditedCells = manualEdited,
                scannedFaces = scanned,
                activeScanFace = scanFace,
                selectedCell = selectedCell,
                activePaintColor = paint,
                wbLocked = wbLocked
            )
        } catch (_: Throwable) {
            InputDraftState(
                puzzleId = puzzleId,
                faces = InputDraftState.defaultFaces(puzzleId),
                rawSamples = InputDraftState.emptyRawSamples(puzzleId),
                selectedCell = InputDraftState.firstEditableCell(puzzleId)
            )
        }
    }

    fun clearDraft(prefs: SharedPreferences, puzzleId: PuzzleId) {
        prefs.edit().remove(KEY_DRAFT_PREFIX + puzzleId.id).apply()
    }

    fun saveColorConfig(prefs: SharedPreferences, config: ColorPaletteConfig) {
        try {
            val root = JSONObject()
            root.put("isCameraCalibrated", config.isCameraCalibrated)
            val hexObj = JSONObject()
            val labObj = JSONObject()
            for (c in StickerColor.entries) {
                hexObj.put(c.code.toString(), config.customHexColors[c] ?: c.defaultHex)
                val lab = config.calibratedLabs[c] ?: ColorScience.hexToLab(c.defaultHex)
                labObj.put(
                    c.code.toString(),
                    JSONObject().apply {
                        put("l", lab.l)
                        put("a", lab.a)
                        put("b", lab.b)
                    }
                )
            }
            root.put("hex", hexObj)
            root.put("lab", labObj)
            prefs.edit().putString(KEY_COLOR_CONFIG, root.toString()).apply()
        } catch (_: Throwable) {
        }
    }

    fun loadColorConfig(prefs: SharedPreferences): ColorPaletteConfig {
        val raw = prefs.getString(KEY_COLOR_CONFIG, null) ?: return ColorPaletteConfig()
        return try {
            val root = JSONObject(raw)
            val isCal = root.optBoolean("isCameraCalibrated", false)
            val hexObj = root.optJSONObject("hex")
            val labObj = root.optJSONObject("lab")
            val hexMap = LinkedHashMap<StickerColor, String>(6)
            val labMap = LinkedHashMap<StickerColor, LabColor>(6)
            for (c in StickerColor.entries) {
                val h = hexObj?.optString(c.code.toString(), c.defaultHex)?.ifBlank { c.defaultHex } ?: c.defaultHex
                hexMap[c] = h
                val lo = labObj?.optJSONObject(c.code.toString())
                labMap[c] = if (lo != null) {
                    LabColor(lo.optDouble("l", 50.0), lo.optDouble("a", 0.0), lo.optDouble("b", 0.0))
                } else {
                    ColorScience.hexToLab(h)
                }
            }
            ColorPaletteConfig(hexMap, labMap, isCal)
        } catch (_: Throwable) {
            ColorPaletteConfig()
        }
    }
}
