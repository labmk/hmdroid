package com.arzumani.hmdroid

import android.content.res.Resources
import java.time.LocalDate
import kotlinx.serialization.json.JsonObject

/** HMBI's `repeat` in words and its `skipped` days, one `YYYY-MM-DD` a line, with a time only where an imported one differs. */
internal object Repeats {
    private val words = mapOf("never" to R.string.repeat_never, "daily" to R.string.repeat_daily, "weekly" to R.string.repeat_weekly,
        "biweekly" to R.string.repeat_biweekly, "monthly" to R.string.repeat_monthly, "yearly" to R.string.repeat_yearly, "custom" to R.string.repeat_custom)

    fun word(resources: Resources, key: String?, choice: String) = if (key == "repeat") words[choice]?.let(resources::getString) ?: choice else choice
    fun days(value: String?): List<String> = value.orEmpty().lines().filter { it.isNotBlank() }
    fun with(value: String?, day: LocalDate): String =
        days(value).let { days -> if (days.any { it.startsWith(day.toString()) }) days else (days + day.toString()).sorted() }.joinToString("\n")
    fun without(value: String?, day: String): String = days(value).filter { it != day }.joinToString("\n")
    fun title(day: String): String = runCatching { EuropeanFormats.date(LocalDate.parse(day.take(10))) }.getOrDefault(day)

    /** What a form asks for depends on the answer above it: the rule with Custom, the days with something that repeats. */
    fun asked(key: String?, form: NativeDraft): Boolean = form.fields.none { it.word("key") == "repeat" } || when (key) {
        "rule" -> form.values["repeat"] == "custom"
        "skipped" -> form.values["repeat"].orEmpty() !in setOf("", "never") || !form.values["skipped"].isNullOrEmpty()
        else -> true
    }
    /** `repeats` says only yes or no; beside `repeat` it says nothing, as no skipped days do. */
    fun saidAlready(key: String?, item: JsonObject): Boolean = key == "repeats" && item.word("repeat") != null ||
        key == "skipped" && days(item.word("skipped")).isEmpty()
}
