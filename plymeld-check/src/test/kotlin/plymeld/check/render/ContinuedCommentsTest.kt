package plymeld.check.render

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import plymeld.check.GcodeReader
import plymeld.gcode.CommentLines
import java.io.BufferedReader
import java.io.StringReader
import java.nio.file.Files

/**
 * The g-code readers on a file whose long comments are continued on `;+` lines (plymeld.gcode.CommentLines): `plymeld
 * render`'s index and the check's reader read it as they read the same file on single lines; control: the continuations
 * read as comments of their own, the index reads other colors and object names.
 */
class ContinuedCommentsTest : StringSpec({
    val colors = (0 until 24).map { "#%06X".format(it * 0x0A0B0C) }
    val name = "a part named at length " + "x".repeat(200)
    val single = buildString {
        append("; filament_colour = ").append(colors.joinToString(";")).append('\n')
        append("; filament_diameter = ").append(List(24) { "1.75" }.joinToString(",")).append('\n')
        append("M83\n; CHANGE_LAYER\n; Z_HEIGHT: 0.2\n; LAYER_HEIGHT: 0.2\n; printing object ").append(name).append('\n')
        append("; FEATURE: Outer wall\nG1 X0 Y0 F1200\nG1 X10 Y0 E0.5\nG1 X10 Y10 E0.5\n; stop printing object ").append(name).append('\n')
        append("; CHANGE_LAYER\n; Z_HEIGHT: 0.4\n; LAYER_HEIGHT: 0.2\nG1 Z0.4\nG1 X0 Y10 E0.5\n")
    }
    val wrapped = CommentLines.wrap(single, 160)

    fun indexOf(text: String): List<Any> {
        val f = Files.createTempFile("continued", ".gcode")
        try {
            Files.writeString(f, text)
            val ix = GcodeIndex.read(f)
            return listOf(ix.colors, ix.diameters, ix.objects.list.toList(), ix.layers.size, ix.layers.map { it.extrudeMoves }, ix.layers.map { it.z })
        } finally { Files.delete(f) }
    }

    "the file's long comments are continued" {
        wrapped shouldNotBe single
        wrapped.lines().all { it.length <= 160 } shouldBe true
        CommentLines.join(wrapped) shouldBe single
    }

    "render's index reads the continued file as the single-line one; control: continuations read as comments of their own do not" {
        val one = indexOf(single)
        one[0] shouldBe colors
        (one[2] as List<*>) shouldBe listOf(name)
        indexOf(wrapped) shouldBe one
        indexOf(wrapped.replace("\n" + CommentLines.CONTINUATION, "\n; +")) shouldNotBe one
    }

    "the check's reader reads the continued file as the single-line one" {
        fun read(t: String) = GcodeReader.parse(BufferedReader(StringReader(t))).let { s -> listOf(s.layers.size, s.totalExtrudedMm, s.totalExtrudeMoveMm, s.layers.map { it.segCount }) }
        read(wrapped) shouldBe read(single)
    }
})
