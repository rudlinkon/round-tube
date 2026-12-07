package com.roundtube

fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return ""
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** 1234567 becomes "1.2M". Empty when the count is unknown. */
fun formatCount(n: Long): String = when {
    n < 0 -> ""
    n < 1_000 -> n.toString()
    n < 1_000_000 -> "%.1fK".format(n / 1_000.0)
    n < 1_000_000_000 -> "%.1fM".format(n / 1_000_000.0)
    else -> "%.1fB".format(n / 1_000_000_000.0)
}.replace(".0", "")

fun joinDots(vararg parts: String?): String = parts.filter { !it.isNullOrEmpty() }.joinToString(" · ")

/** YouTube sends descriptions and comments as HTML; this keeps the text and line breaks. */
fun String.stripHtml(): String =
    replace(Regex("<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&nbsp;", " ").replace("&amp;", "&")
