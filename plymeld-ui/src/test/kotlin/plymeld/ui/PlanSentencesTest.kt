package plymeld.ui

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.commands.Product
import plymeld.config.ConfigStack
import plymeld.core.decide.Plan
import java.nio.file.Path

/**
 * What step 4 shows of a plan (JobState.planSentences), read without a window: the text, not how it is drawn. A search that
 * a time limit (method.search.time.max) cut short says so in a sentence of its own, after the plan's; the plan's text, which
 * the step's drawer shows, holds what was not reached. Control: the same job with no limit has no such sentence.
 */
class PlanSentencesTest : StringSpec({
    val repo: Path = Path.of("..").toAbsolutePath().normalize()
    val config = repo.resolve("test-models").resolve("config").toString() + java.io.File.separator + "0*.toml"
    fun planned(vararg values: String): Pair<Product, Plan> {
        val pr = Product(ConfigStack.load(listOf(config), listOf("method.search.log.enabled=false", "method.search.layer.heights=3") + values), listOf(repo.resolve("test-models/holeblock.stl")), null) { }
        return pr to pr.decide()
    }

    "a search the time limit cut short is said in step 4's sentences, last; control: with no limit there is no such sentence" {
        // a limit that has passed before the first candidate is measured
        val (pr, cut) = planned("method.search.time.max=0.000001 s")
        cut.cutShort.size shouldBe 1
        val sentences = JobState.planSentences(pr, cut)
        sentences.size shouldBe 2
        sentences.first() shouldContain "flat layers"
        sentences.last() shouldBe "the search was cut short by the time limit (method.search.time.max): another run or machine may choose a different plan"
        // what was not reached is in the plan's text
        cut.describe() shouldContain cut.cutShort.single()
        // control
        val (whole, plan) = planned()
        plan.cutShort.shouldBeEmpty()
        JobState.planSentences(whole, plan).size shouldBe 1
        JobState.planSentences(whole, plan).joinToString() shouldNotContain "cut short"
        plan.describe() shouldNotContain "cut short by the time limit"
    }
})
