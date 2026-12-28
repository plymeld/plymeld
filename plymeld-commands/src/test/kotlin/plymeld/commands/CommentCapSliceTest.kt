package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import plymeld.gcode.CommentLines
import java.nio.file.Files
import java.nio.file.Path

/**
 * A slice's comment lines within the machine's cap (`hardware.machine.<key>.gcode.comment.max`): the hole block from a file
 * whose name is longer than the cap, a start template with a comment line longer than it, and the bundled model's long
 * notes in the source block. Every comment line of the file within the cap, and the file joined back holding each of those
 * long lines whole, and the source block reading back the values in force; control: the same slice with the cap raised to
 * 2000 writes them on single lines, over 160, so the slice did have comments to continue. A cap under 4 is refused.
 */
class CommentCapSliceTest : StringSpec({
    val root = Path.of("..").toAbsolutePath().normalize()
    val cfs = Files.newDirectoryStream(root.resolve("test-models/config"), "0*.toml").use { it.map { p -> p.toString() }.sorted() }
    val dir = Files.createTempDirectory("plymeld-comment-cap")
    val name = "a-model-file-whose-name-is-long-enough-to-push-every-line-that-names-it-past-the-comment-cap-of-one-hundred-and-sixty-characters-holeblock.stl"
    val model = dir.resolve(name).also { Files.copy(root.resolve("test-models/holeblock.stl"), it) }
    val note = "; a start template comment line that is long on purpose: it goes on and on past the cap so that the writer has to continue it on the lines after it, word after word after word"
    val start = dir.resolve("start.toml").also { Files.writeString(it, "[hardware.machine.example-corexy]\ngcode.start = \"\"\"\nG28\n$note\nG90\n\"\"\"\n") }

    fun slice(out: String, vararg values: String): Pair<Int, String> {
        val o = dir.resolve(out)
        val status = Commands.invoke(listOf("slice") + (cfs + start.toString()).flatMap { listOf("-cf", it) } +
            (listOf("plan.pose=as-given", "plan.placement=center") + values).flatMap { listOf("-cv", it) } + listOf("-m", model.toString(), "-o", o.toString()), { })
        return status to (if (Files.exists(o)) Files.readString(o) else "")
    }

    "every comment line within the bundled cap of 160, the long ones continued and joined back whole; control: under a cap of 2000 they are single lines over 160" {
        val (status, text) = slice("capped.gcode")
        status shouldBe 0
        val over = CommentLines.tooLong(text.lineSequence(), 160)
        withClue(over.joinToString()) { over.shouldBeEmpty() }
        val joined = CommentLines.lines(text)
        joined.contains(note) shouldBe true
        joined.any { name in it && it.length > 160 } shouldBe true
        text.lines().any { it.startsWith(CommentLines.CONTINUATION) } shouldBe true
        // the source block reads back as the values in force: the long notes whole
        val block = SourceBlock.read(text, "capped.gcode")
        block.models.single().name shouldBe name
        // control: the cap raised, the same comments on single lines
        val (status2, wide) = slice("wide.gcode", "hardware.machine.example-corexy.gcode.comment.max=2000")
        status2 shouldBe 0
        wide.lines().none { it.startsWith(CommentLines.CONTINUATION) } shouldBe true
        CommentLines.tooLong(wide.lineSequence(), 160).isNotEmpty() shouldBe true
        // the commands alike: the two files differ only in their comments
        fun commands(t: String) = t.lines().filterNot { CommentLines.isComment(it) || it.isBlank() }
        commands(text) shouldBe commands(wide)
    }

    "a cap too small to hold a continuation is refused" {
        (slice("tiny.gcode", "hardware.machine.example-corexy.gcode.comment.max=3").first != 0) shouldBe true
    }
})
