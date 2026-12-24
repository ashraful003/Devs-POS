package com.devsstream.pos.engine

object Money {
    const val POISHA_PER_BDT = 100L
    const val BPS_DENOMINATOR = 10_000L

    fun divRoundHalfUp(numerator: Long, denominator: Long): Long {
        require(numerator >= 0) { "negative amounts are not supported: $numerator" }
        require(denominator > 0) { "denominator must be positive: $denominator" }
        return (2 * numerator + denominator) / (2 * denominator)
    }

    fun percentOf(amount: Long, bps: Long): Long = divRoundHalfUp(amount * bps, BPS_DENOMINATOR)

    fun roundToWholeBdt(poisha: Long): Long = divRoundHalfUp(poisha, POISHA_PER_BDT) * POISHA_PER_BDT

    fun format(poisha: Long): String {
        val negative = poisha < 0
        val abs = if (negative) -poisha else poisha
        val whole = abs / POISHA_PER_BDT
        val frac = abs % POISHA_PER_BDT
        val grouped = whole.toString().reversed().chunked(3).joinToString(",").reversed()
        return (if (negative) "-" else "") + grouped + "." + frac.toString().padStart(2, '0')
    }

    fun formatWhole(poisha: Long): String {
        val s = format(poisha)
        return s.substringBeforeLast('.')
    }

    fun parse(text: String): Long? {
        val t = text.trim().replace(",", "")
        if (t.isEmpty()) return null
        val parts = t.split('.')
        if (parts.size > 2) return null
        val whole = parts[0].ifEmpty { "0" }
        val frac = if (parts.size == 2) parts[1] else ""
        if (!whole.all { it.isDigit() } || !frac.all { it.isDigit() } || frac.length > 2) return null
        if (whole.length > 12) return null
        return whole.toLong() * POISHA_PER_BDT + frac.padEnd(2, '0').toLong()
    }
}
