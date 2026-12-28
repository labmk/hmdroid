package com.arzumani.hmdroid

import java.time.LocalDate

internal object ScanNames {
    fun suggested(kind: String = "Scan", date: LocalDate = LocalDate.now()) = "$kind ${EuropeanFormats.date(date)}.pdf"
    fun normalize(input: String, date: LocalDate = LocalDate.now()): String? {
        var stem = input.trim()
        while (stem.endsWith(".pdf", ignoreCase = true)) stem = stem.dropLast(4).trim()
        if (stem.isEmpty()) return suggested(date = date)
        if (stem.length > 180 || stem.any { it.isISOControl() || it in "\"/\\" }) return null
        return "$stem.pdf"
    }
}
