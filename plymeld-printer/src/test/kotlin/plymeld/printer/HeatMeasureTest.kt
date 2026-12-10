package plymeld.printer

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The heat measurement (HeatMeasure, HeatFit, HeatTrace) against the test's own heaters: a trace made from a heater of
 * known rise, lag and cool, and a simulated printer whose nozzles follow such a heater on a simulated clock. No printer
 * is contacted.
 *  - the fit finds the rise and the cool, and a lag never shorter than the heater's (the readings are a second apart);
 *  - two heaters of different rises fit to different rises (the fit reads the trace, not a constant);
 *  - the measurement drives each tool up, down and up, restores its target as found, and is refused while printing;
 *  - a trace without a cool, or without a heat, is refused; the CSV reads back as written.
 */
class HeatMeasureTest : StringSpec({
    /** The test's heater: [rise] C/s once [lag] s after its target is raised, [cool] C/s down, holding at its target. */
    class SimHeater(val rise: Double, val lag: Double, val cool: Double, var c: Double, var target: Double) {
        var setAt = 0.0
        fun set(t: Double, to: Double) { target = to; setAt = t }
        fun step(t: Double, dt: Double) {
            if (target > c) { if (t - setAt >= lag) c = minOf(target, c + rise * dt) }
            else if (target < c) c = maxOf(target, c - cool * dt)
        }
    }

    /** A printer of [heaters] on a simulated clock: each state request advances the heaters to the clock. */
    class Sim(val heaters: List<SimHeater>, var status: Status = Status.IDLE) : Printer {
        var t = 0.0; private var at = 0.0
        val sent = ArrayList<String>()
        override val key = "sim"; override val protocol = Protocol.MOONRAKER
        override val capabilities = setOf(Capability.STATE, Capability.SET_NOZZLE_TEMPERATURE)
        private fun advance() { while (at + 0.01 <= t) { at += 0.01; heaters.forEach { it.step(at, 0.01) } } }
        override fun state(): PrinterState {
            advance()
            return PrinterState(key, "sim", status, status.words, Reported.NotReported("x"), Reported.NotReported("x"), Reported.NotReported("x"),
                Reported.NotReported("x"), Reported.NotReported("x"), Reported.NotReported("x"), Reported.NotReported("x"),
                heaters.mapIndexed { i, h -> Heater("T${i + 1}", Reported.Value(h.c), Reported.Value(h.target)) }, Reported.NotReported("x"),
                Reported.NotReported("x"), Reported.NotReported("x"), null, emptyList())
        }
        override fun setNozzleTemperature(tool: Int, celsius: Int): String {
            advance(); heaters[tool - 1].set(t, celsius.toDouble()); sent += "T$tool $celsius"; return "set T$tool $celsius"
        }
    }

    /** A trace of one heater, read every [every] s: up from [from] to [to], down to [from], up again. */
    fun trace(h: SimHeater, from: Double, to: Double, every: Double = 1.0): List<HeatSample> {
        val out = ArrayList<HeatSample>(); var t = 0.0
        val plan = listOf(0.0 to from, 1.0 to to, 200.0 to from, 400.0 to to, 600.0 to to)
        var k = 0; var sub = 0.0
        while (t <= 600.0) {
            while (k < plan.size && plan[k].first <= t) { h.set(t, plan[k].second); k++ }
            out += HeatSample(t, 1, h.c, h.target)
            repeat((every / 0.01).toInt()) { sub += 0.01; h.step(sub, 0.01) }
            t += every
        }
        return out
    }

    "the fit finds the heater's rise and cool, and a lag no shorter than its own" {
        val f = HeatFit.fit(trace(SimHeater(2.0, 5.0, 1.0, 120.0, 120.0), 120.0, 220.0), 1.0).single()
        println("  ${f.words()} (the heater: 2 C/s after 5 s, cooling 1 C/s)")
        (Math.abs(f.riseCps - 2.0) < 0.05) shouldBe true
        (f.lagS >= 5.0 && f.lagS <= 7.0) shouldBe true                           // one reading's interval of slack, the step counted from the reading before
        (Math.abs(f.coolCps - 1.0) < 0.05) shouldBe true
        f.heats shouldBe 2; f.cools shouldBe 1
        // the model's time to the target never short of the trace's own: the second heat, 100 C
        val took = trace(SimHeater(2.0, 5.0, 1.0, 120.0, 120.0), 120.0, 220.0).let { s -> s.first { it.tS > 400 && it.actualC >= 219.0 }.tS - 399.0 }
        (f.lagS + 100 / f.riseCps >= took) shouldBe true
    }

    "control: a slower heater fits slower" {
        val f = HeatFit.fit(trace(SimHeater(1.0, 5.0, 0.5, 120.0, 120.0), 120.0, 220.0), 1.0).single()
        (Math.abs(f.riseCps - 1.0) < 0.05) shouldBe true
        (Math.abs(f.coolCps - 0.5) < 0.05) shouldBe true
    }

    "a trace with no cool, or no heat, is refused with why; the CSV reads back as written" {
        val up = trace(SimHeater(2.0, 5.0, 1.0, 120.0, 120.0), 120.0, 220.0).filter { it.tS < 150 }
        shouldThrow<IllegalArgumentException> { HeatFit.fit(up, 1.0) }.message!! shouldContain "no cool to read"
        val flat = (0..50).map { HeatSample(it.toDouble(), 1, 200.0, 200.0) }
        shouldThrow<IllegalArgumentException> { HeatFit.fit(flat, 1.0) }.message!! shouldContain "no heat to read"
        val s = listOf(HeatSample(0.0, 1, 120.5, 120.0), HeatSample(1.0, 2, 121.25, 220.0))
        HeatTrace.fromCsv(HeatTrace.toCsv(s)) shouldContainExactly s
        shouldThrow<IllegalArgumentException> { HeatTrace.fromCsv("t,tool\n1,2") }.message!! shouldContain "header"
    }

    "the measurement drives each tool up, down and up on a simulated printer, fits it, and sets its target back" {
        val sim = Sim(listOf(SimHeater(2.0, 5.0, 1.0, 30.0, 0.0), SimHeater(1.5, 8.0, 0.8, 30.0, 0.0)))
        val said = ArrayList<String>()
        val samples = HeatMeasure(sim, 120, 220, 1.0, 1.0, 5.0, 900.0, { sim.t }, { sim.t += it }, { said += it }).run(listOf(1, 2))
        sim.sent shouldContainExactly listOf("T1 220", "T1 120", "T1 220", "T1 0", "T2 220", "T2 120", "T2 220", "T2 0")
        val fits = HeatFit.fit(samples, 1.0)
        fits.forEach { println("  ${it.words()}") }
        fits.map { it.tool } shouldContainExactly listOf(1, 2)
        (Math.abs(fits[0].riseCps - 2.0) < 0.05 && Math.abs(fits[1].riseCps - 1.5) < 0.05) shouldBe true
        (fits[0].lagS >= 5.0 && fits[1].lagS >= 8.0) shouldBe true
        (Math.abs(fits[0].coolCps - 1.0) < 0.05 && Math.abs(fits[1].coolCps - 0.8) < 0.05) shouldBe true
        sim.heaters.map { it.target } shouldContainExactly listOf(0.0, 0.0)
    }

    "control: refused while the printer prints, nothing set; a step that never gets there stops at the time-out, the target set back" {
        val busy = Sim(listOf(SimHeater(2.0, 5.0, 1.0, 200.0, 200.0)), Status.PRINTING)
        shouldThrow<IllegalStateException> { HeatMeasure(busy, 120, 220, 1.0, 1.0, 5.0, 900.0, { busy.t }, { busy.t += it }, {}).run(listOf(1)) }.message!! shouldContain "is printing"
        busy.sent shouldBe emptyList()
        val weak = Sim(listOf(SimHeater(0.01, 5.0, 1.0, 30.0, 0.0)))
        shouldThrow<IllegalStateException> { HeatMeasure(weak, 120, 220, 1.0, 1.0, 5.0, 60.0, { weak.t }, { weak.t += it }, {}).run(listOf(1)) }.message!! shouldContain "did not get within"
        weak.sent shouldContainExactly listOf("T1 220", "T1 0")
    }

    "the heat program heats, cools and heats each tool, then turns it off; no move" {
        val g = HeatMeasure.program(listOf(1, 3), 120, 220, 5.0, 300.0)
        g shouldContain "M109 S220 T0"; g shouldContain "M104 S120 T2"; g shouldContain "G4 S300"; g shouldContain "M104 S0 T2"
        g.lines().none { it.startsWith("G0") || it.startsWith("G1") } shouldBe true
    }
})
