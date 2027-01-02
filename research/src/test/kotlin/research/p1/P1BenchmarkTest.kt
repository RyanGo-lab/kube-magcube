package research.p1

import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.LabColor
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.StickerColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import research.ResearchIO
import java.io.File

/**
 * P1 红橙误识别独立 A/B 基准测试套件。
 *
 * 严格声明：
 * - [syntheticRedOrangeAbBenchmark] 全部基于物理前向合成数据（见 [SyntheticScanSimulator]），
 *   绝不伪装为真机实拍提升；
 * - [realCaptureDatasetBenchmarkIfPresent] 专门用于实拍样本评估；当前工作区缺少实拍红橙样本，
 *   文件不存在时通过 JUnit Assume 显式跳过，不伪造数据。
 */
class P1BenchmarkTest {

    private data class RowStats(
        val conditionId: String,
        val method: String,
        val scans: Int,
        val roTotal: Int,
        val roErrL2: Int,
        val roErrFinal: Int,
        val roSwapFinal: Int,
        val anyCellTotal: Int,
        val anyCellErrFinal: Int,
        val exactMatchScans: Int,
        val validScans: Int,
        val falseValidScans: Int,
        val totalMs: Double
    ) {
        fun pct(num: Int, den: Int): Double = if (den == 0) 0.0 else 100.0 * num / den
        fun roErrL2Pct() = pct(roErrL2, roTotal)
        fun roErrFinalPct() = pct(roErrFinal, roTotal)
        fun roSwapFinalPct() = pct(roSwapFinal, roTotal)
        fun anyErrFinalPct() = pct(anyCellErrFinal, anyCellTotal)
        fun exactPct() = pct(exactMatchScans, scans)
        fun validPct() = pct(validScans, scans)
        fun falseValidPct() = pct(falseValidScans, scans)
        fun avgMs() = totalMs / scans
    }

    /** 校验研究管线基线复刻与正式 LabColorResolver.auditScannedCube 的一致性（避免评测口径漂移）。 */
    @Test
    fun parityWithFormalAuditScannedCube() {
        var tested = 0
        var exactSame = 0
        for (cond in SyntheticScanSimulator.allConditions) {
            for (i in 0 until 10) {
                val scan = SyntheticScanSimulator.simulate(cond, seed = 1000 + cond.id.hashCode() + i)
                val formal = P1Candidates.runBaselineFormal(scan.rawSamples)
                val replica = P1Candidates.runConfigurable("Baseline_Replica", scan.rawSamples)
                tested++
                if (formal.finalState == replica.finalState && formal.passedValidation == replica.passedValidation) {
                    exactSame++
                }
            }
        }
        ResearchIO.log("P1 baseline parity: $exactSame / $tested exact matches with formal auditScannedCube")
        assertEquals("Baseline_Replica must match formal auditScannedCube 100%", tested, exactSame)
    }

    /** 合成数据集独立 A/B 基准：7 种光照/魔方工况 × 200 次合法随机打乱 = 1,400 次全盘扫描。 */
    @Test
    fun syntheticRedOrangeAbBenchmark() {
        val scansPerCond = 200
        val methods: List<Pair<String, (SyntheticScanSimulator.SimulatedScan) -> P1Candidates.RunOutput>> = listOf(
            "Baseline_Formal" to { s -> P1Candidates.runBaselineFormal(s.rawSamples) },
            "CandB_OKLCh" to { s -> P1Candidates.runConfigurable("CandB_OKLCh", s.rawSamples, useOkLch = true) },
            "CandC_VonKries" to { s -> P1Candidates.runCandCVonKriesFormal(s.rawSamples) },
            "CandD_CornerChirality" to { s -> P1Candidates.runConfigurable("CandD_CornerChirality", s.rawSamples, useCornerChirality = true) },
            "Combo_C_plus_D" to { s -> P1Candidates.runConfigurable("Combo_C_plus_D", s.rawSamples, useCornerChirality = true, preprocessVonKries = true) }
        )

        val rows = ArrayList<RowStats>()
        for ((ci, cond) in SyntheticScanSimulator.allConditions.withIndex()) {
            val scans = List(scansPerCond) { i ->
                SyntheticScanSimulator.simulate(cond, seed = 202700 + ci * 1000 + i)
            }
            // 同时用 Baseline_Replica 单独记录基线 L2 误判率（因为 Baseline_Formal 接口只返回终审后结果）
            val baseL2ByScan = scans.map { P1Candidates.runConfigurable("Baseline_Replica", it.rawSamples).l2Assigned }

            for ((mName, runner) in methods) {
                var roTotal = 0; var roErrL2 = 0; var roErrFinal = 0; var roSwapFinal = 0
                var anyTotal = 0; var anyErrFinal = 0
                var exactScans = 0; var validScans = 0; var falseValid = 0
                val t0 = System.nanoTime()

                for (si in scans.indices) {
                    val scan = scans[si]
                    val truth = SyntheticScanSimulator.truthMap(scan.truthState)
                    val out = runner(scan)
                    val l2Map = if (mName == "Baseline_Formal") baseL2ByScan[si] else out.l2Assigned
                    val finalMap = SyntheticScanSimulator.truthMap(out.finalState)

                    var allCorrect = true
                    for ((k, tCol) in truth) {
                        val isCenter = k.row == 1 && k.col == 1
                        val pFinal = finalMap[k]
                        val pL2 = l2Map[k]
                        anyTotal++
                        if (pFinal != tCol) { anyErrFinal++; allCorrect = false }
                        if (!isCenter && (tCol == StickerColor.R || tCol == StickerColor.O)) {
                            roTotal++
                            if (pL2 != tCol) roErrL2++
                            if (pFinal != tCol) {
                                roErrFinal++
                                if ((tCol == StickerColor.R && pFinal == StickerColor.O) ||
                                    (tCol == StickerColor.O && pFinal == StickerColor.R)) {
                                    roSwapFinal++
                                }
                            }
                        }
                    }
                    if (out.passedValidation) {
                        validScans++
                        if (!allCorrect) falseValid++
                    }
                    if (allCorrect && out.passedValidation) exactScans++
                }
                val elapsedMs = (System.nanoTime() - t0) / 1e6
                rows.add(
                    RowStats(
                        conditionId = cond.id, method = mName, scans = scansPerCond,
                        roTotal = roTotal, roErrL2 = roErrL2, roErrFinal = roErrFinal, roSwapFinal = roSwapFinal,
                        anyCellTotal = anyTotal, anyCellErrFinal = anyErrFinal,
                        exactMatchScans = exactScans, validScans = validScans, falseValidScans = falseValid,
                        totalMs = elapsedMs
                    )
                )
            }
        }

        // 写 CSV
        val csv = StringBuilder(
            "dataset_type,condition,method,scans,ro_err_l2_pct,ro_err_final_pct,ro_swap_final_pct,any_cell_err_final_pct,exact_state_pass_pct,validator_pass_pct,false_valid_pct,avg_ms_per_scan\n"
        )
        for (r in rows) {
            csv.append(
                "SYNTHETIC_ONLY,${r.conditionId},${r.method},${r.scans}," +
                    "${"%.2f".format(r.roErrL2Pct())},${"%.2f".format(r.roErrFinalPct())},${"%.2f".format(r.roSwapFinalPct())}," +
                    "${"%.2f".format(r.anyErrFinalPct())},${"%.1f".format(r.exactPct())},${"%.1f".format(r.validPct())}," +
                    "${"%.1f".format(r.falseValidPct())},${"%.2f".format(r.avgMs())}\n"
            )
        }
        ResearchIO.write("P1_synthetic_R1.csv", csv.toString())

        // 写 JSON（含全局汇总与显式声明）
        val json = StringBuilder("{\n  \"dataset_type\": \"SYNTHETIC_ONLY\",\n  \"real_capture_samples\": 0,\n  \"scans_per_condition\": $scansPerCond,\n  \"rows\": [\n")
        rows.forEachIndexed { idx, r ->
            json.append(
                "    {\"condition\":\"${r.conditionId}\",\"method\":\"${r.method}\",\"scans\":${r.scans}," +
                    "\"ro_err_l2_pct\":${"%.2f".format(r.roErrL2Pct())},\"ro_err_final_pct\":${"%.2f".format(r.roErrFinalPct())}," +
                    "\"ro_swap_final_pct\":${"%.2f".format(r.roSwapFinalPct())},\"any_cell_err_final_pct\":${"%.2f".format(r.anyErrFinalPct())}," +
                    "\"exact_state_pass_pct\":${"%.1f".format(r.exactPct())},\"validator_pass_pct\":${"%.1f".format(r.validPct())}," +
                    "\"false_valid_pct\":${"%.1f".format(r.falseValidPct())},\"avg_ms_per_scan\":${"%.2f".format(r.avgMs())}}" +
                    (if (idx < rows.lastIndex) "," else "") + "\n"
            )
        }
        json.append("  ]\n}\n")
        ResearchIO.write("P1_synthetic_R1.json", json.toString())

        ResearchIO.log("P1 synthetic A/B summary:\n$csv")

        // 合理性护栏断言（不强行要求所有候选必胜，仅确保日光基线健康且总数据产出完整）
        val c1Base = rows.first { it.conditionId == "C1_daylight_clean" && it.method == "Baseline_Formal" }
        assertTrue("daylight clean baseline exact match should be >= 95%, got ${c1Base.exactPct()}%", c1Base.exactPct() >= 95.0)
        assertEquals(SyntheticScanSimulator.allConditions.size * methods.size, rows.size)
    }

    /**
     * 实拍红橙样本评测入口（与合成基准严格隔离）。
     *
     * 预期文件（位于 gitignore 保护的 research/private/ 下，不入库）：
     *   research/private/real_ro_samples.csv
     * CSV 表头（每个 scan_id 需含完整 54 行，对应 6 面 × 9 格）：
     *   scan_id,lighting,cube_model,face,row,col,truth_color,lab_l,lab_a,lab_b,overexposed_ratio,sample_count
     *
     * 当前工作区无实拍红橙样本，文件缺失时通过 Assume 显式跳过，不伪造实拍指标。
     */
    @Test
    fun realCaptureDatasetBenchmarkIfPresent() {
        val file = File(ResearchIO.researchDir(), "private/real_ro_samples.csv")
        Assume.assumeTrue(
            "跳过实拍红橙基准：未找到 ${file.path}（本轮工作区实拍红橙样本=0，请按 P1_SURVEY_AND_AB_ZH.md 协议补采后复跑）",
            file.exists() && file.length() > 0
        )

        val lines = file.readLines().drop(1).filter { it.isNotBlank() }
        val byScan = lines.groupBy { it.split(",")[0].trim() }
        val out = StringBuilder("dataset_type,scan_id,lighting,method,ro_err_final_pct,any_cell_err_final_pct,exact_match,validator_pass\n")

        for ((scanId, scanLines) in byScan) {
            if (scanLines.size != 54) continue
            val lighting = scanLines.first().split(",")[1].trim()
            val truth = LinkedHashMap<CellKey, StickerColor>(54)
            val faceMap = Face.STANDARD_ORDER.associateWith { MutableList<CellSampleResult?>(9) { null } }

            for (ln in scanLines) {
                val p = ln.split(",").map { it.trim() }
                val face = Face.valueOf(p[3])
                val r = p[4].toInt(); val c = p[5].toInt()
                val col = StickerColor.valueOf(p[6])
                val lab = LabColor(p[7].toDouble(), p[8].toDouble(), p[9].toDouble())
                val over = p[10].toFloat()
                val cnt = p[11].toInt()
                truth[CellKey(face, r, c)] = col
                faceMap[face]!![r * 3 + c] = CellSampleResult(
                    lab = lab, previewRgb = ColorScience.labToRgbInt(lab),
                    overexposedRatio = over, isOverexposed = over > 0.6f, sampleCount = cnt
                )
            }

            val runs = listOf(
                P1Candidates.runBaselineFormal(faceMap),
                P1Candidates.runConfigurable("CandB_OKLCh", faceMap, useOkLch = true),
                P1Candidates.runCandCVonKriesFormal(faceMap),
                P1Candidates.runConfigurable("CandD_CornerChirality", faceMap, useCornerChirality = true),
                P1Candidates.runConfigurable("Combo_C_plus_D", faceMap, useCornerChirality = true, preprocessVonKries = true)
            )
            for (res in runs) {
                val pred = SyntheticScanSimulator.truthMap(res.finalState)
                var roN = 0; var roE = 0; var anyE = 0
                for ((k, t) in truth) {
                    if (pred[k] != t) anyE++
                    if (!(k.row == 1 && k.col == 1) && (t == StickerColor.R || t == StickerColor.O)) {
                        roN++; if (pred[k] != t) roE++
                    }
                }
                val exact = anyE == 0 && res.passedValidation
                out.append("REAL_CAPTURE,$scanId,$lighting,${res.method},${"%.2f".format(100.0 * roE / roN)},${"%.2f".format(100.0 * anyE / 54.0)},$exact,${res.passedValidation}\n")
            }
        }
        ResearchIO.write("P1_real_R1.csv", out.toString())
        ResearchIO.log("P1 real capture results written:\n$out")
    }
}
