package com.laurio.charting.data

import android.content.Context
import org.json.JSONObject

/**
 * The sample visit lines per patient (assets/samples/visit_scripts.json, made from VISIT-SCRIPTS.md
 * in the repo root). Feeds the Dictate tab's Sample line button.
 */
class SampleScripts(context: Context) {
    private val byPatient: Map<Long, List<String>> = runCatching {
        val text = context.assets.open("samples/visit_scripts.json").bufferedReader().use { it.readText() }
        val scripts = JSONObject(text).getJSONObject("scripts")
        buildMap<Long, List<String>> {
            scripts.keys().forEach { key ->
                val arr = scripts.getJSONArray(key)
                put(key.toLong(), (0 until arr.length()).map { arr.getString(it) })
            }
        }
    }.getOrDefault(emptyMap())

    fun forPatient(patientId: Long): List<String> = byPatient[patientId].orEmpty()
}
