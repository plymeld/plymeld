package plymeld.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon

/**
 * Where an object may be sparse is worked out once per layer and kept for all its filaments' areas ([Regions.Cores]): each
 * filament's regions must be the ones it gets on its own, vertex for vertex. A leaning, waisted object of 24 layers, its
 * inner area split between two filaments. Control: cores kept from another object give other regions.
 */
class RegionCoresTest : StringSpec({
    val layers = 24
    fun outline(i: Int, lean: Long): List<Polygon> {
        val r = 9_000.0 + 1_500 * Math.sin(i / 4.0)
        return listOf(Polygon(LongArray(120) { k -> val a = 2 * Math.PI * (k / 2) / 60; Math.round(if (k % 2 == 0) lean * i + r * Math.cos(a) else 0.8 * r * Math.sin(a)) }))
    }
    fun regions(r: List<LayerRegions>) = r.map { l -> listOf(l.topSurface, l.bottomSurface, l.internalSolid, l.sparse).map { ps -> ps.map { it.xy.toList() } } }
    fun classified(lean: Long, cores: (Int) -> Regions.Cores): List<List<List<List<List<Long>>>>> {
        val whole = List(layers) { outline(it, lean) }
        val inner = whole.map { Offset.offset(it, -860) }
        val left = listOf(Polygon(longArrayOf(-50_000, -50_000, 1_200, -50_000, 1_200, 50_000, -50_000, 50_000)))
        return listOf(inner.map { Booleans.intersection(it, left) }, inner.map { Booleans.difference(it, left) }).mapIndexed { k, part ->
            LayerCache.clear()          // nothing remembered from another call: the cores alone are shared
            regions(Regions.classify(whole, part, 5, 4, coverInners = inner, cores = cores(k)))
        }
    }

    "two filaments' regions from shared cores are those each gets on its own" {
        val shared = Regions.Cores(layers)
        val own = classified(220) { Regions.Cores(layers) }
        classified(220) { shared } shouldBe own
        // there is sparse and shell in both, or the comparison says nothing
        for (f in own) { f.any { it[3].isNotEmpty() } shouldBe true; f.any { it[2].isNotEmpty() } shouldBe true }
    }
    "control: cores kept from another object give other regions" {
        val other = Regions.Cores(layers)
        classified(420) { other }
        (classified(220) { other } == classified(220) { Regions.Cores(layers) }) shouldBe false
    }
})
