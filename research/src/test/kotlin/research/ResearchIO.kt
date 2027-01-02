package research

import java.io.File

/** 研究测试的结果落盘工具：结果写入 research/results（仅数值与表格，不含任何私有素材）。 */
object ResearchIO {
    fun researchDir(): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            val c = File(d, "research")
            if (c.isDirectory && File(c, "STATUS.md").exists()) return c
            d = d.parentFile
        }
        error("research/ dir not found from ${System.getProperty("user.dir")}")
    }

    fun write(name: String, text: String) {
        val f = File(researchDir(), "results/$name")
        f.parentFile.mkdirs()
        f.writeText(text)
    }

    fun log(msg: String) = println("[R1] $msg")
}
