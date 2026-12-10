package com.laurio.charting.data

/**
 * Splits a .sql script into single statements, because Android's execSQL runs one at a time.
 * Respects quoted strings (seed.sql has semicolons inside text, e.g. 'Works days; patient alone')
 * and skips -- comments.
 */
object SqlScript {
    fun split(script: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inString = false
        var i = 0
        while (i < script.length) {
            val ch = script[i]
            if (!inString && ch == '-' && i + 1 < script.length && script[i + 1] == '-') {
                while (i < script.length && script[i] != '\n') i++
                continue
            }
            if (ch == '\'') {
                if (inString && i + 1 < script.length && script[i + 1] == '\'') {
                    sb.append("''")   // escaped quote inside a string
                    i += 2
                    continue
                }
                inString = !inString
            }
            if (ch == ';' && !inString) {
                val stmt = sb.toString().trim()
                if (stmt.isNotEmpty()) out.add(stmt)
                sb.setLength(0)
            } else {
                sb.append(ch)
            }
            i++
        }
        val last = sb.toString().trim()
        if (last.isNotEmpty()) out.add(last)
        return out
    }
}
