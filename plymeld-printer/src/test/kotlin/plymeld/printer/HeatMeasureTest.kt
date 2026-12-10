package plymeld.printer

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The heat measurement (HeatMeasure, HeatFit, HeatTrace) against the test's own heaters: a trace made from a heater of
 * known rise and lag, and a simulated printer whose nozzles follow such a heater on a simulated clock. No printer is
 * contacted. The heaters also cool, by Newton's law toward the test's 23 C room (their own share a second).
 *  - the fit finds the rise, and a lag never shorter than the heater's (the readings are a second apart), from both heats
 *    to the printing temperature (from the floor and from halfway), each stated beside the model's time for it;
 *  - two heaters of different rises fit to different rises (the fit reads the trace, not a constant);
 *  - a heater that is not one line (slower near the top) still fits a model never short of a heat, and its stated error
 *    is larger than a straight heater's;
 *  - given the room, the fit finds the heater's cooling share from its cool toward halfway; control: a faster cooler fits
 *    faster; no room given, or no cool in the trace, no cooling is read;
 *  - the measurement drives each tool to the floor, up, down to halfway and up, restores its target as found, and is
 *    refused while printing; a trace with no heat is refused; the CSV reads back as written.
 */
class HeatMeasureTest : StringSpec({
    val room = 23.0
    /**
     * The test's heater: [rise] C/s once [lag] s after its target is raised ([rise2] above [knee] C); with its target
     * below, cooling by [loss] of its temperature above the room a second, held at its target.
     */
    class SimHeater(val rise: Double, val lag: Double, val loss: Double, var c: Double, var target: Double, val rise2: Double = rise, val knee: Double = 1e9) {
        var setAt = 0.0
        fun set(t: Double, to: Double) { target = to; setAt = t }
        fun step(t: Double, dt: Double) {
            if (target > c) { if (t - setAt >= lag) c = minOf(target, c + (if (c >= knee) rise2 else rise) * dt) }
            else if (target < c) c = maxOf(target, c - loss * (c - room) * dt)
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

    /** A trace of one heater, read every [every] s: up from [from] to [to], down toward halfway, up again. */
    fun trace(h: SimHeater, from: Double, to: Double, every: Double = 1.0): List<HeatSample> {
        val out = ArrayList<HeatSample>(); var t = 0.0
        val plan = listOf(0.0 to from, 1.0 to to, 200.0 to (from + to) / 2, 400.0 to to, 600.0 to to)
        var k = 0; var sub = 0.0
        while (t <= 600.0) {
            while (k < plan.size && plan[k].first <= t) { h.set(t, plan[k].second); k++ }
            out += HeatSample(t, 1, h.c, h.target)
            repeat((every / 0.01).toInt()) { sub += 0.01; h.step(sub, 0.01) }
            t += every
        }
        return out
    }

    "the fit finds the heater's rise and a lag no shorter than its own, from both heats, each beside the model's time" {
        val f = HeatFit.fit(trace(SimHeater(2.0, 5.0, 0.005, 120.0, 120.0), 120.0, 220.0), 1.0).single()
        println("  ${f.words()} (the heater: 2 C/s after 5 s)")
        (Math.abs(f.riseCps - 2.0) < 0.05) shouldBe true
        (f.lagS >= 5.0 && f.lagS <= 7.0) shouldBe true                           // one reading's interval of slack, the step counted from the reading before
        f.heats.size shouldBe 2
        f.heats.map { Math.round(it.fromC) } shouldContainExactly listOf(120L, 170L)
        f.heats.all { it.modelS >= it.readS } shouldBe true                      // the model's time never short of a heat read
        (f.overS < 2.0) shouldBe true
        f.words() shouldContain "2 heat(s) read"
    }

    "control: a slower heater fits slower" {
        val f = HeatFit.fit(trace(SimHeater(1.0, 5.0, 0.005, 120.0, 120.0), 120.0, 220.0), 1.0).single()
        (Math.abs(f.riseCps - 1.0) < 0.05) shouldBe true
    }

    "given the room, the cooling share is read from the cool toward halfway; control: a faster cooler fits faster" {
        val f = HeatFit.fit(trace(SimHeater(2.0, 5.0, 0.005, 120.0, 120.0), 120.0, 220.0), 1.0, room).single()
        println("  ${f.words()} (the heater: 0.5 %/s toward 23 C)")
        val c = f.cooling!!
        (Math.abs(c.lossPerS - 0.005) < 0.0002) shouldBe true
        (c.readings >= 20) shouldBe true
        (c.offC < 1.0) shouldBe true
        f.words() shouldContain "cools 0.5"
        val fast = HeatFit.fit(trace(SimHeater(2.0, 5.0, 0.012, 120.0, 120.0), 120.0, 220.0), 1.0, room).single()
        println("  ${fast.words()} (the heater: 1.2 %/s)")
        (Math.abs(fast.cooling!!.lossPerS - 0.012) < 0.0005) shouldBe true
        (fast.cooling.lossPerS > c.lossPerS * 2) shouldBe true
        // no room given: no cooling; a trace with no cool: none read
        HeatFit.fit(trace(SimHeater(2.0, 5.0, 0.005, 120.0, 120.0), 120.0, 220.0), 1.0).single().cooling shouldBe null
        val up = (0..100).map { HeatSample(it.toDouble(), 1, minOf(220.0, 120.0 + 2.0 * maxOf(0, it - 5)), if (it == 0) 120.0 else 220.0) }
        HeatFit.fit(up, 1.0, room).single().cooling shouldBe null
    }

    "a synthetic exponential trace: the cooling share written into it, read back; control: the wrong room reads a different share" {
        // a nozzle heated 120 to 220 C at 2 C/s, then set to 100 C and falling as 30 + 190 e^(-0.008 t) toward a 30 C room
        fun synthetic(): List<HeatSample> {
            val out = ArrayList<HeatSample>()
            for (i in 0..60) out += HeatSample(i.toDouble(), 1, minOf(220.0, 120.0 + 2.0 * maxOf(0, i - 3)), if (i == 0) 120.0 else 220.0)
            for (i in 1..150) out += HeatSample(60.0 + i, 1, maxOf(100.0, 30.0 + 190.0 * Math.exp(-0.008 * i)), 100.0)
            return out
        }
        val f = HeatFit.fit(synthetic(), 1.0, 30.0).single()
        println("  ${f.words()} (written: 0.8 %/s toward 30 C)")
        (Math.abs(f.cooling!!.lossPerS - 0.008) < 1e-6) shouldBe true
        (f.cooling.offC < 1e-6) shouldBe true
        val wrong = HeatFit.fit(synthetic(), 1.0, 0.0).single().cooling!!
        (Math.abs(wrong.lossPerS - 0.008) > 0.0005) shouldBe true
        (wrong.offC > 0.1) shouldBe true
    }

    "a heater that is not one line still fits a model never short of a heat, and states a larger error than a straight one" {
        // 2 C/s up to 200 C, 1 C/s above: the heat from halfway spends more of its rise in the slow part
        val bent = HeatFit.fit(trace(SimHeater(2.0, 5.0, 0.005, 120.0, 120.0, rise2 = 1.0, knee = 200.0), 120.0, 220.0), 1.0).single()
        val straight = HeatFit.fit(trace(SimHeater(2.0, 5.0, 0.005, 120.0, 120.0), 120.0, 220.0), 1.0).single()
        println("  ${bent.words()}")
        bent.heats.all { it.modelS >= it.readS } shouldBe true
        (bent.overS > straight.overS + 2.0) shouldBe true
    }

    "a trace with no heat to the top target is refused with why; the CSV reads back as written" {
        val flat = (0..50).map { HeatSample(it.toDouble(), 1, 200.0, 200.0) }
        shouldThrow<IllegalArgumentException> { HeatFit.fit(flat, 1.0) }.message!! shouldContain "no heat to read"
        val down = (0..50).map { HeatSample(it.toDouble(), 1, 220.0 - it, if (it == 0) 220.0 else 120.0) }
        shouldThrow<IllegalArgumentException> { HeatFit.fit(down, 1.0) }.message!! shouldContain "no heat to read"
        val s = listOf(HeatSample(0.0, 1, 120.5, 120.0), HeatSample(1.0, 2, 121.25, 220.0))
        HeatTrace.fromCsv(HeatTrace.toCsv(s)) shouldContainExactly s
        shouldThrow<IllegalArgumentException> { HeatTrace.fromCsv("t,tool\n1,2") }.message!! shouldContain "header"
    }

    "the measurement drives each tool to the floor, up, down to halfway and up on a simulated printer, fits it, and sets its target back" {
        val sim = Sim(listOf(SimHeater(2.0, 5.0, 0.005, 30.0, 0.0), SimHeater(1.5, 8.0, 0.004, 30.0, 0.0)))
        val said = ArrayList<String>()
        val samples = HeatMeasure(sim, 120, 220, 1.0, 1.0, 5.0, 900.0, { sim.t }, { sim.t += it }, { said += it }).run(listOf(1, 2))
        sim.sent shouldContainExactly listOf("T1 120", "T1 220", "T1 170", "T1 220", "T1 0", "T2 120", "T2 220", "T2 170", "T2 220", "T2 0")
        val fits = HeatFit.fit(samples, 1.0)
        fits.forEach { println("  ${it.words()}") }
        fits.map { it.tool } shouldContainExactly listOf(1, 2)
        (Math.abs(fits[0].riseCps - 2.0) < 0.05 && Math.abs(fits[1].riseCps - 1.5) < 0.05) shouldBe true
        (fits[0].lagS >= 5.0 && fits[1].lagS >= 8.0) shouldBe true
        fits.all { it.heats.size == 2 } shouldBe true                            // the heat from cold to the floor is not one of them
        val cools = HeatFit.fit(samples, 1.0, room).map { it.cooling!!.lossPerS }
        println("  cooling read: ${cools.map { "%.4f".format(java.util.Locale.ROOT, it) }} /s (the heaters: 0.005, 0.004)")
        (Math.abs(cools[0] - 0.005) < 0.0003 && Math.abs(cools[1] - 0.004) < 0.0003) shouldBe true
        sim.heaters.map { it.target } shouldContainExactly listOf(0.0, 0.0)
    }

    "control: refused while the printer prints, nothing set; a step that never gets there stops at the time-out, the target set back" {
        val busy = Sim(listOf(SimHeater(2.0, 5.0, 0.005, 200.0, 200.0)), Status.PRINTING)
        shouldThrow<IllegalStateException> { HeatMeasure(busy, 120, 220, 1.0, 1.0, 5.0, 900.0, { busy.t }, { busy.t += it }, {}).run(listOf(1)) }.message!! shouldContain "is printing"
        busy.sent shouldBe emptyList()
        val weak = Sim(listOf(SimHeater(0.01, 5.0, 0.005, 30.0, 0.0)))
        shouldThrow<IllegalStateException> { HeatMeasure(weak, 120, 220, 1.0, 1.0, 5.0, 60.0, { weak.t }, { weak.t += it }, {}).run(listOf(1)) }.message!! shouldContain "did not get within"
        weak.sent shouldContainExactly listOf("T1 120", "T1 0")
    }

    "the heat program brings each tool to the floor, heats it, lets it cool toward halfway, heats it again, then turns it off; no move" {
        val g = HeatMeasure.program(listOf(1, 3), 120, 220, 5.0, 300.0)
        g shouldContain "M109 S120 T0"; g shouldContain "M109 S220 T0"; g shouldContain "M104 S170 T2"; g shouldContain "G4 S300"; g shouldContain "M104 S0 T2"
        g.lines().count { it == "M109 S220 T2" } shouldBe 2
        g.lines().none { it.startsWith("G0") || it.startsWith("G1") } shouldBe true
    }
})
