package plymeld.core.calibrate

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.util.Locale

/** A graded pad: its gap and the space between its roof's lines (µm; null = touching), how its support came off and how its underside looks ([SupportInstructions.GRADES]). */
class SupportReading(val pad: Int, val gapUm: Long, val spacingUm: Long?, val release: String, val underside: String) {
    companion object {
        /**
         * The gap and roof spacing the readings choose, the one rule: of the pads whose support came off clean (release graded
         * good), those whose underside graded best; of those the smallest gap, and at that gap the closest roof (touching the
         * closest). Null where no support came off clean: then no pad on the plate is far enough off its support.
         */
        fun choose(pads: List<SupportReading>): SupportReading? = pads.filter { it.release == SupportInstructions.GRADES.first() }
            .minWithOrNull(compareBy({ SupportInstructions.GRADES.indexOf(it.underside) }, { it.gapUm }, { it.spacingUm ?: 0L }))
    }
}

/**
 * The page that goes with each support plate ([SupportPlate]): the question, what to do before printing, the conditions, a
 * labeled picture, the pads, how to take the support off and grade each pad twice, what each kind of result means (decided
 * before printing), and how the readings are written back.
 */
object SupportInstructions {
    /** The grades of a pad's support coming off and of its underside, best first: the ironing plate's. */
    val GRADES = IroningInstructions.GRADES
    val RELEASE = mapOf("good" to "it came off by hand, in one piece or a few, and nothing of it is left on the pad",
        "marginal" to "it came off with a tool or in many pieces, or left threads or patches that had to be picked off",
        "bad" to "the roof, or part of it, stayed on the pad, or the pad tore or broke")
    val UNDERSIDE = mapOf("good" to "flat, its lines side by side",
        "marginal" to "uneven: lines sagging or standing apart in places, but closed",
        "bad" to "lines hanging loose, or gaps between them")

    /** Writes [mdFile] and its picture beside it (same name, .png). */
    fun write(mdFile: java.nio.file.Path, spec: SupportSpec, plate: SupportPlate, info: PlateInstructions.Info) {
        val png = mdFile.resolveSibling(mdFile.fileName.toString().removeSuffix(".md") + ".png")
        picture(png, spec, plate)
        java.nio.file.Files.writeString(mdFile, markdown(spec, info, png.fileName.toString()))
    }

    /** A pad's gap and spacing in words: "0.2 mm gap, roof lines touching". */
    fun describe(spec: SupportSpec, p: SupportPad): String = "${mm(spec.gapUm(p))} mm gap, roof lines ${spacing(p.spacingUm)}"
    fun spacing(um: Long?): String = um?.let { "${mm(it)} mm apart" } ?: "touching"

    fun markdown(spec: SupportSpec, info: PlateInstructions.Info, pngName: String): String {
        val sb = StringBuilder()
        fun l(s: String = "") { sb.append(s).append('\n') }
        val g = SupportGeometry; val s = spec.part.settings
        val second = listOf(spec.body, spec.roof).filter { it.spool != spec.part.spool }.distinctBy { it.spool }
        val pair = "hardware.filament.${spec.part.filament}.support.${spec.roof.filament}"
        l("# Support plate: ${info.filament} on ${info.machine}, tool ${info.tool + 1}")
        l()
        l("Made by plymeld ${info.version} on ${info.date} for `${info.gcodeName}`" + (info.predictedMin?.let { ", about ${n(it, 0)} min to print (plymeld's estimate; heating and any levelling come on top)" } ?: "") + ".")
        l("One base, ${n(spec.baseW / 1e3, 0)} x ${n(spec.baseD / 1e3, 0)} mm, with **${spec.pads.size} pads** in a row, each a flat plate held up by support, at its own gap over the support and its own roof spacing. " +
            "**The question: how close may support come to `${spec.part.filament}`, and how closed may its roof be, and still come off clean** when the roof is laid in `${spec.roof.filament}`. Too close and support tears the model as it comes off; too far and the underside over it droops.")
        l()
        if (info.warnings.isNotEmpty()) { l("**Warnings:**"); l(); for (w in info.warnings) l("- $w"); l() }
        l("## Before you print")
        l()
        l("1. ${PlateInstructions.SPEED_AND_FLOW}")
        l("2. **Run any other calibration your printer offers before a print**: nozzle or tool offsets on a multi-tool machine (a tool's height offset is part of the gap when a second tool lays the roof), a z-offset, its own flow or pressure-advance calibration.")
        l("3. **Clean the bed**${if (info.plate.isNotEmpty()) ", and use the build plate the file was made for (`${info.plate}`)" else ""}; the bed heats to ${info.bedTempC} C.")
        l("4. **Load `${spec.part.filament}` on tool ${spec.part.tool + 1}**" + second.joinToString("") { ", **`${it.filament}` on tool ${it.tool + 1}**" } + ", dry: moisture makes support cling and undersides rough.")
        Levelling.page(info.levelling)?.let { l(); l(it) }
        l()
        l("## What the plate prints with")
        l()
        l("| condition | value |")
        l("|---|---|")
        l("| the pads | `${spec.part.filament}`, tool ${spec.part.tool + 1}, ${spec.part.tempC} C (its print temperature), waited for before them; the base's first layer at ${s.nozzleTempFirstC} C |")
        l("| the support's body | `${spec.body.filament}`, tool ${spec.body.tool + 1}, ${spec.body.tempC} C |")
        l("| the support's roof | `${spec.roof.filament}`, tool ${spec.roof.tool + 1}, ${spec.roof.tempC} C; ${spec.roofLayers} layer(s) (plan.support.interface.top_layers) at up to ${n(spec.roofSpeed, 0)} mm/s |")
        l("| layer height | ${mm(spec.layerUm)} mm; the first layer ${mm(spec.firstLayerUm)} mm; ${spec.layers} layers |")
        l("| support line width | ${mm(s.supportWidthUm)} mm |")
        l("| pressure advance | ${info.pressureAdvance} |")
        l("| bed | ${info.bedTempC} C${if (info.plate.isNotEmpty()) " (build plate `${info.plate}`)" else ""} |")
        l()
        l("The pads and their support are laid as a slice lays them: the same support generator, lines, order, speeds, and part fan, with your settings. The base's layers above the first print at ${n(spec.frame.speed, 0)} mm/s." +
            (if (second.isNotEmpty()) " Each filament change purges into the tower beside the base." else ""))
        l()
        l("## The plate")
        l()
        l("![The plate from above and from the front: the pads, their labels, and their gaps]($pngName)")
        l()
        l("- **The pads** are ${n(g.pad / 1e3, 0)} mm wide and reach ${n(g.pad / 1e3, 0)} mm forward from a wall of their own, ${mm(spec.undersideUm - spec.baseTop)} mm above the base. The base's **front-left corner is cut off**: pad 1 is the one beside it.")
        l("- **The labels**, raised on the base in front of each pad: nearest the pad its **gap** in mm, the air left between the support's roof and the pad; in front of it, after a `=`, the **space between the roof's lines** in mm (`=0`: the lines touch, a closed roof).")
        l()
        l("| pad | gap (mm) | roof lines |")
        l("|---|---|---|")
        for (p in spec.pads) l("| ${p.index + 1} | ${mm(spec.gapUm(p))} (${p.gapLayers} layer${if (p.gapLayers == 1) "" else "s"}) | ${spacing(p.spacingUm)} |")
        l()
        l("## How to grade the pads")
        l()
        l("Let the plate cool, and leave the base on the bed or hold it down. Take the support off one pad at a time, **from the widest gap to the smallest**: grip it low, by its body, and pull it forward. Give each pad **two grades**:")
        l()
        l("**release**, how its support came off the pad above it (not off the base below it):")
        for (k in GRADES) l("- **$k**: ${RELEASE.getValue(k)}.")
        l()
        l("**underside**, how the face that lay over the support looks, seen in the light the print will be seen in:")
        for (k in GRADES) l("- **$k**: ${UNDERSIDE.getValue(k)}.")
        l()
        l("Where the roof stayed on the pad, its underside cannot be seen: grade it bad too. The same where a pad failed to print.")
        l()
        l("| pad | gap, roof | release | underside | what you saw |")
        l("|---|---|---|---|---|")
        for (p in spec.pads) l("| ${p.index + 1} | ${describe(spec, p)} |  |  |  |")
        l()
        l("### What the results mean (decided before printing)")
        l()
        l("The rule: of the pads whose release is good, the ones with the best underside; of those the smallest gap; at that gap the closest roof.")
        l()
        l("- **The small gaps hold and the wide ones release clean, their undersides rougher** (the expected result): the choice is the smallest gap that lets go with the best underside.")
        l("- **Every pad releases clean**: the smallest gap is chosen; a plate at a thinner layer height can try a smaller one still.")
        l("- **No pad releases clean**: nothing is saved. Print the plate again with wider gaps (`--gaps`), or lay the roof in a filament that does not stick to this one (`--interface-filament`).")
        l("- **A more open roof releases at a gap where a closed one holds**: the contact holds the support, not the gap; the opener roof is chosen where its underside is as good.")
        l("- **Every underside is bad, at the smallest gap too**: not the gap: look at the filament's temperature and part fan, and its overhang settings.")
        l()
        l("### What to enter")
        l()
        l("`plymeld calibrate support readings ${info.gcodeName} -o readings.toml` writes the sheet to grade. Replace every `?`, then `plymeld calibrate support values readings.toml` saves the choice with the filament, for this roof filament: `$pair.gap.top.min` and, for an open roof, `$pair.interface.spacing`. " +
            "A slice takes them for support under `${spec.part.filament}` roofed in `${spec.roof.filament}`, rounding the gap up to whole layers of its own; a gap or spacing you set under `plan.support` yourself stays in force over them.")
        return sb.toString()
    }

    /** The picture: the plate from above (its base, labels, and each pad's top roof layer as laid), and from the front (each pad over its support). */
    fun picture(file: java.nio.file.Path, spec: SupportSpec, plate: SupportPlate) {
        System.setProperty("java.awt.headless", "true")
        val W = 1800; val side = 50
        val s = (W - 2.0 * side) / spec.baseW
        val front = spec.topZ * s; val topH = spec.baseD * s
        val H = (150 + front + 70 + topH + 40).toInt()
        val img = BufferedImage(W, H, BufferedImage.TYPE_INT_RGB); val gr = img.createGraphics()
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        gr.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        gr.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        gr.color = Color(250, 250, 252); gr.fillRect(0, 0, W, H)
        val roofC = Color(200, 90, 20); val bodyC = Color(120, 160, 210); val partC = Color(70, 70, 78)
        gr.color = Color.BLACK; gr.font = Font("SansSerif", Font.BOLD, 22)
        gr.drawString("Support plate: ${spec.pads.size} pads; each pad's gap over its support, and the space between its roof's lines", side, 38)
        gr.font = Font("SansSerif", Font.PLAIN, 16)
        gr.drawString("Upper: from the front (dark the pads, light their walls behind, blue the support's body, orange its roof). Lower: from above, with each pad's top roof layer as laid.", side, 66)
        val paths = plate.program().steps.filterIsInstance<plymeld.program.Extrude>()
        // from the front: every line as its extent across the plate, at its height, the walls (behind the support) first
        val fy = 110 + front
        fun wall(e: plymeld.program.Extrude) = SupportCheck.padOf(e.exact!!.label)?.let { (_, f) -> !f.startsWith("support") && e.zUm <= spec.undersideUm } == true
        for (e in paths.sortedBy { !wall(it) }) {
            val cell = e.exact!!.label; if (cell == SupportPlate.TOWER) continue
            val xs = e.xy.filterIndexed { i, _ -> i % 2 == 0 }
            gr.color = if (wall(e)) Color(215, 215, 222) else colorOf(cell, roofC, bodyC, partC)
            val x0 = side + (xs.min() - e.widthUm / 2 - spec.originXUm) * s; val x1 = side + (xs.max() + e.widthUm / 2 - spec.originXUm) * s
            // (the body's lines one by one would fill its silhouette anyway)
            gr.fill(java.awt.geom.Rectangle2D.Double(x0, fy - e.zUm * s, x1 - x0, e.heightUm * s))
        }
        // from above
        val ty = fy + 70 + topH
        fun px(x: Long) = side + (x - spec.originXUm) * s
        fun py(y: Long) = ty - (y - spec.originYUm) * s
        gr.color = Color(232, 232, 236)
        val o = plate.outline(); val base = java.awt.geom.Path2D.Double()
        for (i in 0 until o.size) if (i == 0) base.moveTo(px(o.x(i)), py(o.y(i))) else base.lineTo(px(o.x(i)), py(o.y(i)))
        base.closePath(); gr.fill(base); gr.color = partC; gr.stroke = BasicStroke(1.5f); gr.draw(base)
        for (p in spec.pads) {
            val roofTop = spec.undersideUm - spec.gapUm(p)
            for (e in paths) {
                val cell = e.exact!!.label
                val roof = cell == SupportPlate.padCell(p, "support interface") && e.zUm == roofTop
                if (!roof && cell != SupportPlate.labelCell(p)) continue
                gr.color = if (roof) roofC else partC
                gr.stroke = BasicStroke((e.widthUm * s).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val m = e.xy.size / 2
                for (i in 0 until if (e.closed) m else m - 1) { val j = (i + 1) % m; gr.draw(Line2D.Double(px(e.xy[2 * i]), py(e.xy[2 * i + 1]), px(e.xy[2 * j]), py(e.xy[2 * j + 1]))) }
            }
            val u = spec.underside(p)
            gr.color = partC; gr.stroke = BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(6f, 4f), 0f)
            val x = px(u[0] + spec.originXUm); val y = py(u[3] + SupportGeometry.wall + spec.originYUm)
            gr.draw(java.awt.geom.Rectangle2D.Double(x, y, (u[2] - u[0]) * s, (u[3] + SupportGeometry.wall - u[1]) * s))
            gr.color = Color.BLACK; gr.font = Font("SansSerif", Font.BOLD, 17)
            val t = "pad ${p.index + 1}"
            gr.drawString(t, (x + ((u[2] - u[0]) * s - gr.fontMetrics.stringWidth(t)) / 2).toInt(), (y + 20).toInt())
            gr.drawString(t, (x + ((u[2] - u[0]) * s - gr.fontMetrics.stringWidth(t)) / 2).toInt(), (fy - front - 10).toInt())
        }
        gr.dispose()
        javax.imageio.ImageIO.write(img, "png", file.toFile())
    }

    private fun colorOf(cell: String, roof: Color, body: Color, part: Color): Color = when (SupportCheck.padOf(cell)?.second) { "support interface" -> roof; "support" -> body; else -> part }
    private fun mm(um: Long) = java.math.BigDecimal(um).movePointLeft(3).stripTrailingZeros().toPlainString()
    private fun n(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
}
