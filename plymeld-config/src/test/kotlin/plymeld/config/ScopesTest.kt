package plymeld.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Where a value may be set: a value under a scope the code never reads is refused by name, not
 * ignored. A pause is the plate's (an object's pause was accepted and ignored before); the weights are the plate's or
 * an object's, never a part's; a travel's route is the plate's alone, its in-island retraction the plate's or an object's; a
 * flat-layer value may be set on a part; the support's speeds on the plate or an object. Declarations written at the object level
 * (plan.object.<key>.pose.turn) are accepted as written.
 */
class ScopesTest : StringSpec({
    fun cfg(vararg kv: Pair<String, Any>, models: List<ModelObject> = emptyList()): Config =
        Config(ConfigStack(kv.map { (k, v) -> ConfigFiles.Entry(k.split('.'), v, "test") }), models)
    val benchy = ModelObject("dual benchy", listOf("hull", "deck"), listOf(1, 2), "benchy.3mf")
    val base = arrayOf<Pair<String, Any>>(
        "hardware.machine.m.build.z" to "250 mm",
        "hardware.tool.t1.machine" to "m", "hardware.tool.t1.bore" to "0.4 mm",
        "hardware.filament.pla.temperature.print" to "210 C",
        "hardware.machine.m.loadout.tool.t1.filament" to "pla")

    "an object's pause is refused by name (the pauses are the plate's); control: the plate's pause is accepted" {
        val e = shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.pause.lid.at" to "4 mm", models = listOf(benchy)) }
        e.message!! shouldContain "plan.pause.<key>.at cannot be set for an object; it applies to the plate"
        (cfg(*base, "plan.pause.lid.at" to "4 mm", models = listOf(benchy)).entry(listOf("plan", "pause", "lid", "at")) != null) shouldBe true
    }
    "a part's priorities are refused (the weights are the plate's or an object's); control: an object's are accepted" {
        val e = shouldThrow<ConfigError> { cfg(*base, "job.object.dual-benchy.part.deck.priorities.quality" to "10", models = listOf(benchy)) }
        e.message!! shouldContain "job.priorities.quality cannot be set for a part; it applies to the plate or an object"
        cfg(*base, "job.object.dual-benchy.priorities.quality" to "10", models = listOf(benchy))
    }
    "a part's in-island retraction is refused with the reason (decided for the object's layer); controls: the object's is accepted, and a part's speed factor" {
        val e = shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.part.deck.mechanism.motion.no_retract_in_island" to "true", models = listOf(benchy)) }
        e.message!! shouldContain "plan.mechanism.motion.no_retract_in_island cannot be set for a part; it applies to the plate or an object: a travel runs between lines"
        cfg(*base, "plan.object.dual-benchy.mechanism.motion.no_retract_in_island" to "true", models = listOf(benchy))
        cfg(*base, "plan.object.dual-benchy.part.deck.mechanism.motion.speed.factor" to "50%", models = listOf(benchy))
        // a refusal with nothing more to say keeps the plain words
        Schema.scopeReason(listOf("plan", "pause", "lid", "at")) shouldBe null
    }
    "an object's travel route (avoid_crossing, detour.*) is refused with the reason (a layer's travels are routed together); controls: the plate's is accepted, and an object's in-island retraction" {
        val e = shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.mechanism.motion.avoid_crossing" to "false", models = listOf(benchy)) }
        e.message!! shouldContain "plan.mechanism.motion.avoid_crossing cannot be set for an object; it applies to the plate: the travels of a layer are routed together"
        shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.mechanism.motion.detour.margin" to "2 mm", models = listOf(benchy)) }
            .message!! shouldContain "plan.mechanism.motion.detour.margin cannot be set for an object; it applies to the plate: the travels of a layer are routed together"
        shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.part.deck.mechanism.motion.detour.inset" to "0.2 mm", models = listOf(benchy)) }
            .message!! shouldContain "detour.inset cannot be set for a part; it applies to the plate:"
        cfg(*base, "plan.mechanism.motion.avoid_crossing" to "false", "plan.mechanism.motion.detour.margin" to "2 mm", models = listOf(benchy))
        cfg(*base, "plan.object.dual-benchy.mechanism.motion.no_retract_in_island" to "false", models = listOf(benchy))
        Schema.scopesOf(listOf("plan", "mechanism", "motion", "detour", "speck", "ratio", "max")) shouldBe setOf(Schema.Scope.PLATE)
        Schema.scopesOf(listOf("plan", "mechanism", "motion", "no_retract_in_island")) shouldBe setOf(Schema.Scope.PLATE, Schema.Scope.OBJECT)
    }
    "an object's or a part's prime line is refused with the reason (one per file, beside the object printed first); controls: the plate's is accepted, and an object's first-layer width" {
        shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.mechanism.adhesion.prime.enabled" to "false", models = listOf(benchy)) }
            .message!! shouldContain "plan.mechanism.adhesion.prime.enabled cannot be set for an object; it applies to the plate: the prime line is laid once per file"
        shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.mechanism.adhesion.prime.length" to "30 mm", models = listOf(benchy)) }
            .message!! shouldContain "plan.mechanism.adhesion.prime.length cannot be set for an object; it applies to the plate: the prime line is laid once per file"
        shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.part.deck.mechanism.adhesion.prime.line" to "near", models = listOf(benchy)) }
            .message!! shouldContain "prime.line cannot be set for a part; it applies to the plate:"
        cfg(*base, "plan.mechanism.adhesion.prime.enabled" to "true", "plan.mechanism.adhesion.prime.line" to "near", "plan.mechanism.adhesion.prime.gap" to "2 mm", models = listOf(benchy))
        cfg(*base, "plan.object.dual-benchy.mechanism.adhesion.first_layer.line.width" to "0.6 mm", models = listOf(benchy))
        Schema.scopesOf(listOf("plan", "mechanism", "adhesion", "prime", "gap")) shouldBe setOf(Schema.Scope.PLATE)
        Schema.scopesOf(listOf("plan", "mechanism", "adhesion", "brim", "width")) shouldBe setOf(Schema.Scope.PLATE, Schema.Scope.OBJECT, Schema.Scope.PART)
    }
    "a flat-layer value may be set on an object or a part; the object-level declarations are accepted as written" {
        cfg(*base, "plan.object.dual-benchy.part.deck.technique.flat.core.layers" to "1", models = listOf(benchy))
        cfg(*base, "plan.object.dual-benchy.technique.flat.layer.height" to "0.1 mm", models = listOf(benchy))
        cfg(*base, "plan.object.dual-benchy.pose.turn" to "1 0 0 0 1 0 0 0 1", models = listOf(benchy))
        Schema.scopesOf(listOf("plan", "technique", "flat", "layer", "height")) shouldBe setOf(Schema.Scope.PLATE, Schema.Scope.OBJECT, Schema.Scope.PART)
        Schema.scopesOf(listOf("plan", "mechanism", "purge", "tower", "x")) shouldBe setOf(Schema.Scope.PLATE)
        Schema.scopesOf(listOf("plan", "insert", "ball", "top")) shouldBe setOf(Schema.Scope.PLATE, Schema.Scope.OBJECT)
    }
    "a part's support speeds are refused (a column of support holds up several parts); controls: an object's are accepted, and a part's support spacing" {
        shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.part.deck.support.speed" to "40 mm/s", models = listOf(benchy)) }
            .message!! shouldContain "plan.support.speed cannot be set for a part; it applies to the plate or an object"
        shouldThrow<ConfigError> { cfg(*base, "plan.object.dual-benchy.part.deck.support.interface.speed" to "20 mm/s", models = listOf(benchy)) }
            .message!! shouldContain "plan.support.interface.speed cannot be set for a part; it applies to the plate or an object"
        cfg(*base, "plan.object.dual-benchy.support.speed" to "40 mm/s", "plan.object.dual-benchy.support.interface.speed" to "20 mm/s", models = listOf(benchy))
        cfg(*base, "plan.object.dual-benchy.part.deck.support.spacing" to "2 mm", models = listOf(benchy))
    }
})
