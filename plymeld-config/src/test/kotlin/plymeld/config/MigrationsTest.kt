package plymeld.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Settings read under their new names ([Migrations]): an old name in a file, under an object's or a part's scope too,
 * reads as its new one with its value converted and a warning naming both; an old name and a new one layer by their
 * sources' order (within one file, the new one stands); a setting that became several reads as each of them. Controls: a path
 * that only starts like an old one, and every other path, read as written, with no warning. And the table itself: every new name is a setting plymeld knows, and no old name is (a change must never
 * shadow a live setting).
 */
class MigrationsTest : StringSpec({
    fun entry(path: String, value: Any, keep: Boolean = false, file: String = "test.toml") = ConfigFiles.Entry(path.split('.'), value, "$file:1", keep)

    "an old name reads as its new one, its value converted, its source and keep mark kept, with a note naming both" {
        val on = Migrations.migrate(entry("plan.layer.walls.inner_first", "true", keep = true))
        val off = Migrations.migrate(entry("plan.layer.walls.inner_first", "false"))
        val e = on.entry!!
        e.key shouldBe "plan.layer.walls.order"
        e.value shouldBe "inner_first"
        e.keep shouldBe true
        e.source shouldBe "test.toml:1"
        off.entry!!.value shouldBe "outer_first"
        val note = on.note!!
        note shouldContain "plan.layer.walls.inner_first (test.toml:1): renamed after plymeld 0.20261109.1"
        note shouldContain "read as plan.layer.walls.order = \"inner_first\""
        note shouldContain "plymeld migrate"
        // a value plymeld supplied (bundled, or a g-code's block): no advice to rewrite a file
        Migrations.migrate(ConfigFiles.Entry(listOf("plan", "layer", "walls", "inner_first"), "false", "bundled 00_defaults.toml:52 (in a.gcode)")).note!!.contains("plymeld migrate") shouldBe false
    }

    "under an object's and a part's scope, the scope kept" {
        Migrations.migrate(entry("plan.object.box.layer.walls.inner_first", "true")).entry!!.key shouldBe "plan.object.box.layer.walls.order"
        Migrations.migrate(entry("plan.object.box.part.lid.layer.walls.inner_first", "false")).entry!!.key shouldBe "plan.object.box.part.lid.layer.walls.order"
    }

    "controls: a path that only starts like an old one, and any other path, read as written with no note" {
        for (p in listOf("plan.layer.walls.inner_first_x", "plan.layer.walls.order", "plan.layer.walls", "hardware.filament.pla.flow", "plan.object.box.layer.walls.style")) {
            val e = entry(p, "1")
            val r = Migrations.migrate(e)
            (r.entry === e) shouldBe true
            r.note shouldBe null
        }
    }

    "in a config: the old name's value in force under the new name, the note a warning; old and new layer by their order" {
        fun config(vararg es: ConfigFiles.Entry) = Config(ConfigStack(ConfigFiles.bundled() + es.toList()), emptyList())
        val old = config(entry("plan.layer.walls.inner_first", "true"))
        old.values["plan.layer.walls.order"]!!.value shouldBe "inner_first"
        old.values.containsKey("plan.layer.walls.inner_first") shouldBe false
        old.warnings.filter { "renamed after plymeld" in it }.size shouldBe 1
        // the later source wins, whichever name it uses
        config(entry("plan.layer.walls.order", "inner_outer_inner"), entry("plan.layer.walls.inner_first", "false", file = "later.toml")).values["plan.layer.walls.order"]!!.value shouldBe "outer_first"
        config(entry("plan.layer.walls.inner_first", "false"), entry("plan.layer.walls.order", "inner_outer_inner")).values["plan.layer.walls.order"]!!.value shouldBe "inner_outer_inner"
        // within one file, whose keys have no order, the new name stands
        config(entry("plan.layer.walls.order", "inner_outer_inner"), entry("plan.layer.walls.inner_first", "false")).values["plan.layer.walls.order"]!!.value shouldBe "inner_outer_inner"
        // a stack built from another's entries keeps its notes
        val first = ConfigStack(listOf(entry("plan.layer.walls.inner_first", "true")))
        ConfigStack(first.all, first.migrated).migrated.size shouldBe 1
        // control: the new name alone, no warning
        config(entry("plan.layer.walls.order", "inner_first")).warnings.filter { "renamed after plymeld" in it }.shouldBeEmpty()
    }

    "a removed setting (a tool's or a toolhead's heat.time) is left out with a note saying why; control: its successor reads as written" {
        for (p in listOf("hardware.tool.t1.heat.time", "hardware.model.my-printer.toolhead.0.heat.time")) {
            val r = Migrations.migrate(entry(p, "15 s"))
            r.entry shouldBe null
            r.note!! shouldContain "removed after plymeld 0.20261207.0"
            r.note shouldContain "heat.rate"
        }
        val kept = entry("hardware.tool.t1.heat.rate", "2 C/s")
        (Migrations.migrate(kept).entry === kept) shouldBe true
        val c = Config(ConfigStack(ConfigFiles.bundled() + entry("hardware.tool.t1.heat.time", "15 s")), emptyList())
        c.values.keys.none { it.endsWith("heat.time") } shouldBe true
        c.warnings.filter { "removed after plymeld" in it }.size shouldBe 1
    }

    "the purge tower's layout and its brim's overlap are removed, left out with a note saying why; control: its fill and its brim's width read as written" {
        for ((k, v, why) in listOf(Triple("layout", "banded", "on every layer"), Triple("brim.overlap", "0.1 mm", "one sheet")))
            for (p in listOf("plan.mechanism.purge.tower.$k", "plan.object.box.mechanism.purge.tower.$k")) {
                val r = Migrations.migrate(entry(p, v))
                r.entry shouldBe null
                r.note!! shouldContain "removed after plymeld 0.20261207.0"
                r.note shouldContain why
            }
        for (kept in listOf(entry("plan.mechanism.purge.tower.fill", "sparse"), entry("plan.mechanism.purge.tower.brim.width", "4 mm"))) (Migrations.migrate(kept).entry === kept) shouldBe true
        val c = Config(ConfigStack(ConfigFiles.bundled() + entry("plan.mechanism.purge.tower.layout", "compact")), emptyList())
        ("plan.mechanism.purge.tower.layout" in c.values.keys) shouldBe false
        c.warnings.filter { "removed after plymeld" in it }.size shouldBe 1
    }

    "tree support's settings are removed, left out with a note naming the body's own; control: the body's spacing reads as written" {
        for (k in listOf("tip_spacing", "tip_diameter", "branch_diameter", "widening", "branch_angle")) {
            for (p in listOf("plan.support.tree.$k", "plan.object.box.support.tree.$k")) {
                val r = Migrations.migrate(entry(p, "2 mm"))
                r.entry shouldBe null
                r.note!! shouldContain "removed after plymeld 0.20261207.0"
                r.note shouldContain "plan.support.spacing"
            }
        }
        val kept = entry("plan.support.spacing", "2 mm")
        (Migrations.migrate(kept).entry === kept) shouldBe true
        val c = Config(ConfigStack(ConfigFiles.bundled() + entry("plan.support.tree.tip_spacing", "3 mm") + entry("plan.support.tree.widening", "5 deg")), emptyList())
        c.values.keys.none { it.startsWith("plan.support.tree") } shouldBe true
        c.warnings.filter { "removed after plymeld" in it }.size shouldBe 2
    }

    "a setting split in two (inner_walls.as_visible) reads as both, on and off, under a scope, as a formula; control: a value no switch has is refused, not guessed" {
        val speed = "plan.mechanism.motion.inner_walls.speed"; val accel = "plan.mechanism.motion.inner_walls.acceleration"
        val old = "plan.mechanism.motion.inner_walls.as_visible"
        fun read(path: String, value: Any, keep: Boolean = false) = Migrations.migrate(entry(path, value, keep))
        fun pairs(r: Migrations.Result) = r.entries.map { it.key to it.value }
        val on = read(old, "true", keep = true)
        pairs(on) shouldBe listOf(speed to "= plan.mechanism.motion.visible.speed", accel to "= plan.mechanism.motion.visible.acceleration")
        on.entries.map { it.keep to it.source }.distinct() shouldBe listOf(true to "test.toml:1")
        on.entry shouldBe null
        val note = on.note!!
        note shouldContain "$old (test.toml:1): split after plymeld 0.20261207.0"
        note shouldContain "read as $speed = \"= plan.mechanism.motion.visible.speed\" and $accel = \"= plan.mechanism.motion.visible.acceleration\""
        for (off in listOf("false", false)) pairs(read(old, off)) shouldBe listOf(speed to "= machine.motion.print.speed", accel to "= machine.motion.print.acceleration")
        pairs(read(old, true)) shouldBe pairs(on)
        read("plan.object.box.mechanism.motion.inner_walls.as_visible", "true").entries.map { it.key } shouldBe
            listOf("plan.object.box.mechanism.motion.inner_walls.speed", "plan.object.box.mechanism.motion.inner_walls.acceleration")
        read("plan.object.box.part.lid.mechanism.motion.inner_walls.as_visible", "false").entries.map { it.key } shouldBe
            listOf("plan.object.box.part.lid.mechanism.motion.inner_walls.speed", "plan.object.box.part.lid.mechanism.motion.inner_walls.acceleration")
        pairs(read(old, "= filament.kind == 'PETG'")).first() shouldBe
            (speed to "= if(filament.kind == 'PETG', plan.mechanism.motion.visible.speed, machine.motion.print.speed)")
        // in a config: in force under both new names, one warning; the later source wins, setting by setting
        fun config(vararg es: ConfigFiles.Entry) = Config(ConfigStack(ConfigFiles.bundled() + es.toList()), emptyList())
        val c = config(entry(speed, "120 mm/s", file = "earlier.toml"), entry(old, "true"), entry(accel, "900 mm/s2"))
        c.values[speed]!!.value shouldBe "= plan.mechanism.motion.visible.speed"
        c.values[accel]!!.value shouldBe "900 mm/s2"
        c.values.containsKey(old) shouldBe false
        c.warnings.filter { "split after plymeld" in it }.size shouldBe 1
        c.warnings.single { "split after plymeld" in it } shouldContain "; $accel as the file itself sets it"
        // nothing set: plymeld's own values, no warning
        config().let { it.warnings.none { w -> "inner_walls" in w } && it.values[speed]!!.value == "= machine.motion.print.speed" } shouldBe true
        shouldThrow<ConfigError> { config(entry(old, "yes")) }.message!! shouldContain speed
    }

    "the gap under support (gap.bottom) reads as the gap set (gap.bottom.value), under a scope too, its least as bundled; controls: the least and the top's gap read as written" {
        for ((old, new) in listOf("plan.support.gap.bottom" to "plan.support.gap.bottom.value", "plan.object.box.support.gap.bottom" to "plan.object.box.support.gap.bottom.value")) {
            val r = Migrations.migrate(entry(old, "0.16 mm", keep = true))
            r.entry!!.key shouldBe new
            r.entry!!.value shouldBe "0.16 mm"
            r.entry!!.keep shouldBe true
            r.note!! shouldContain "$old (test.toml:1): renamed after plymeld 0.20261207.0"
            r.note shouldContain "read as $new = \"0.16 mm\""
        }
        for (p in listOf("plan.support.gap.bottom.min", "plan.support.gap.bottom.value", "plan.support.gap.top.value")) {
            val kept = entry(p, "0.3 mm")
            (Migrations.migrate(kept).entry === kept) shouldBe true
        }
        val c = Config(ConfigStack(ConfigFiles.bundled() + entry("plan.support.gap.bottom", "0.16 mm")), emptyList())
        c.values["plan.support.gap.bottom.value"]!!.value shouldBe "0.16 mm"
        c.values.containsKey("plan.support.gap.bottom") shouldBe false
        c.values["plan.support.gap.bottom.min"]!!.value shouldBe "= plan.support.gap.top.min"
        c.warnings.filter { "renamed after plymeld" in it }.size shouldBe 1
    }

    "the table: every new name a setting plymeld knows, no old name one (a change never shadows a live setting)" {
        for (c in Migrations.CHANGES) {
            (Schema.find(c.oldSegments.map { if (it == "<key>") "k" else it }) == null) shouldBe true
            val new = when (c) { is Migrations.Renamed -> listOf(c.new); is Migrations.Split -> c.new; is Migrations.Removed -> emptyList() }
            for (p in new) (Schema.find(p.split('.').map { if (it == "<key>") "k" else it }) != null) shouldBe true
        }
    }

    "a plan of several objects that records no gap is read with 0; controls: one object, a gap set by anyone but plymeld, and no plan file keep what is in force" {
        fun at(key: String, value: String, source: String) = ConfigFiles.Entry(key.split('.'), value, source)
        fun gap(vararg es: ConfigFiles.Entry) = ConfigStack(ConfigFiles.bundled() + es.toList()).entry(listOf("plan", "objects", "gap"))!!.value
        val print = at("plan.source_fingerprint.model.a", "x", "p.toml:9")
        val a = at("plan.object.a.pose.label", "as given", "p.toml:3"); val b = at("plan.object.b.pose.label", "as given", "p.toml:5")
        gap(print, a, b) shouldBe "0 mm"
        gap(print, a) shouldBe "5 mm"
        gap(a, b) shouldBe "5 mm"
        gap(print, a, b, at("plan.objects.gap", "8 mm", "p.toml:2")) shouldBe "8 mm"
        gap(at("plan.objects.gap", "3 mm", "my.toml:2"), print, a, b) shouldBe "3 mm"
        // a stack built from another's entries reads the same, once
        val again = ConfigStack(ConfigStack(ConfigFiles.bundled() + listOf(print, a, b)).all)
        again.all.count { Migrations.isUnrecordedGap(it) } shouldBe 1
    }
})
