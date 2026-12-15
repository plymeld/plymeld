package plymeld.core.calibrate

/**
 * Edits that make a calibration plate's lift controls able to fail (`plymeld calibrate` and the plates' tests). The writer
 * lifts straight up by the travel lift before every retracting travel of its own, and over every line already laid in the
 * travel's way (KlipperWriter's clearance), so a plate written without its own lifts is lifted by the writer anyway, and its
 * check rightly finds nothing wrong: such a control would not be caught. One edit serves the CLI and the tests.
 */
object LiftControls {
    /**
     * [text] with the writer's lifts into every cell whose marker line [cell] matches taken out: each Z-only move after the
     * cell's marker and before its first sideways move. The travel there then runs at the height of what it leaves, as a plate
     * without its own lifts would: what a lift control needs to be caught. The drop onto the cell's first line comes after
     * the sideways move and stays.
     */
    fun withoutWriterLifts(text: String, cell: Regex): String {
        val out = ArrayList<String>()
        var dropping = false
        for (l in text.lines()) {
            if (cell.matches(l)) { dropping = true; out += l; continue }
            if (dropping && l.startsWith("G1 X")) dropping = false
            if (dropping && Z_ONLY.matches(l)) continue
            out += l
        }
        return out.joinToString("\n")
    }

    /** Any cell's marker. */
    val ANY_CELL = Regex("; CELL: .*")
    private val Z_ONLY = Regex("G1 Z[0-9.]+( F[0-9.]+)?")
}
