package com.laurio.charting.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * The typed request forms (Phase 5.7): Medication, Equipment, Services, Other. Dropdowns hold the choices; a form is
 * stored as JSON (chart_edit value) and turned into the request's item, details and reason here.
 */
object RequestForm {
    const val MED = "medication"
    const val EQUIP = "equipment"
    const val SERVICE = "services"
    const val OTHER = "other"

    val TYPES = listOf(MED to "Medication", EQUIP to "Equipment", SERVICE to "Services (aide, therapy)", OTHER to "Other")

    val UNITS = listOf("mg", "mcg", "g", "units", "mL", "tablets", "puffs", "drops", "L/min")
    val ROUTES = listOf(
        "by mouth", "subcut", "IM", "IV", "inhaled", "nebulized", "sublingual", "topical", "transdermal",
        "eye drops", "ear drops", "nasal", "rectal", "nasal cannula",
    )
    /** The three most used routes, shown first; the rest follow a divider, A to Z. */
    val COMMON_ROUTES = listOf("by mouth", "subcut", "inhaled")

    fun routeOrder(valid: List<String>): Pair<List<String>, List<String>> {
        val top = COMMON_ROUTES.filter { it in valid }
        return top to valid.filterNot { it in top }.sortedBy { it.lowercase(Locale.US) }
    }

    /** Which routes a drug can be given by, from its RxNorm dose forms ("Injectable Product", "Oral Tablet"...). */
    fun routesFromForms(forms: List<String>): List<String> {
        val f = forms.joinToString(" | ").lowercase(Locale.US)
        val out = LinkedHashSet<String>()
        fun any(vararg w: String) = w.any { f.contains(it) }
        // Sublingual tablets alone don't make a drug one you swallow (nitroglycerin).
        val swallowed = f.replace("sublingual tablet", "").replace("buccal", "")
        if (listOf("oral", "tablet", "capsule", "pill", "chewable", "elixir", "syrup").any { swallowed.contains(it) }) out += "by mouth"
        if (any("sublingual", "buccal")) out += "sublingual"
        if (any("injectable", "injection", "syringe", "auto-injector", "pen injector", "cartridge")) out += listOf("subcut", "IM", "IV")
        if (any("inhalation solution", "inhalation suspension", "nebul")) out += "nebulized"
        if (any("inhaler", "inhalation powder", "inhalation spray", "metered dose", "inhalant")) out += "inhaled"
        if (any("gas for inhalation", "medical gas")) out += listOf("nasal cannula", "inhaled")
        if (any("transdermal", "patch")) out += "transdermal"
        if (any("ophthalmic")) out += "eye drops"
        if (any("otic")) out += "ear drops"
        if (any("nasal")) out += "nasal"
        if (any("rectal", "suppository", "enema")) out += "rectal"
        if (any("topical", "cream", "ointment", "lotion", "cutaneous", "shampoo", "medicated pad", "foam") ||
            (any("gel") && !any("oral gel"))
        ) out += "topical"
        return out.filter { it in ROUTES }
    }

    val FREQS = listOf(
        "once daily", "twice daily", "three times daily", "four times daily", "every 4 hours", "every 6 hours",
        "every 8 hours", "every 12 hours", "at bedtime", "weekly", "as needed", "continuous", "one time",
    )
    val DURATION_UNITS = listOf("days", "weeks", "months", "ongoing")
    const val OTHER_CHOICE = "Other (type it)"
    val EQUIPMENT = listOf(
        "Cane", "Quad cane", "Walker", "Rollator", "Wheelchair", "Shower chair", "Tub transfer bench",
        "Bedside commode", "Raised toilet seat", "Grab bars", "Hospital bed", "Pressure-relief mattress",
        "Home oxygen", "Nebulizer", "Pulse oximeter", "Blood pressure monitor", "Glucometer", "Scale",
        "Reacher", "Hoyer lift", OTHER_CHOICE,
    )
    val SERVICES = listOf(
        "Home health aide", "Physical therapy", "Occupational therapy", "Speech therapy",
        "Medical social worker", "Dietitian", "Wound care nurse", OTHER_CHOICE,
    )

    /** Common home-health drugs (generic names). A name not here or on the patient's list is checked with RxNorm. */
    val DRUGS = listOf(
        "Acetaminophen", "Albuterol", "Alendronate", "Allopurinol", "Alprazolam", "Amiodarone", "Amlodipine",
        "Amoxicillin", "Amoxicillin-clavulanate", "Apixaban", "Aspirin", "Atenolol", "Atorvastatin", "Azithromycin",
        "Baclofen", "Benzonatate", "Bisacodyl", "Budesonide", "Budesonide-formoterol", "Bumetanide", "Bupropion",
        "Calcium carbonate", "Carbidopa-levodopa", "Carvedilol", "Cefuroxime", "Ceftriaxone", "Cephalexin",
        "Chlorthalidone", "Ciprofloxacin", "Citalopram", "Clindamycin", "Clonazepam", "Clonidine", "Clopidogrel",
        "Colchicine", "Cyanocobalamin", "Cyclobenzaprine", "Dabigatran", "Dapagliflozin", "Dexamethasone",
        "Digoxin", "Diltiazem", "Docusate", "Donepezil", "Doxycycline", "Dulaglutide", "Duloxetine",
        "Empagliflozin", "Enalapril", "Enoxaparin", "Escitalopram", "Famotidine", "Fentanyl", "Ferrous sulfate",
        "Finasteride", "Fluconazole", "Fluoxetine", "Fluticasone", "Fluticasone-salmeterol", "Folic acid",
        "Furosemide", "Gabapentin", "Glimepiride", "Glipizide", "Guaifenesin", "Haloperidol", "Heparin",
        "Hydralazine", "Hydrochlorothiazide", "Hydrocodone-acetaminophen", "Hydromorphone", "Ibuprofen",
        "Insulin aspart", "Insulin detemir", "Insulin glargine", "Insulin lispro", "Insulin NPH", "Ipratropium",
        "Ipratropium-albuterol", "Isosorbide dinitrate", "Isosorbide mononitrate", "Lactulose", "Levetiracetam",
        "Levofloxacin", "Levothyroxine", "Lidocaine", "Linagliptin", "Liraglutide", "Lisinopril", "Loperamide",
        "Lorazepam", "Losartan", "Magnesium oxide", "Melatonin", "Memantine", "Metformin", "Methylprednisolone",
        "Metoclopramide", "Metolazone", "Metoprolol succinate", "Metoprolol tartrate", "Metronidazole",
        "Mirtazapine", "Montelukast", "Morphine", "Mupirocin", "Naproxen", "Nitrofurantoin", "Nitroglycerin",
        "Nystatin", "Olanzapine", "Omeprazole", "Ondansetron", "Oxybutynin", "Oxycodone", "Oxygen", "Pantoprazole",
        "Pioglitazone", "Polyethylene glycol", "Potassium chloride", "Pravastatin", "Prednisone", "Pregabalin",
        "Quetiapine", "Risperidone", "Rivaroxaban", "Rosuvastatin", "Sacubitril-valsartan", "Semaglutide", "Senna",
        "Sertraline", "Silver sulfadiazine", "Simvastatin", "Sitagliptin", "Sodium chloride", "Spironolactone",
        "Sulfamethoxazole-trimethoprim", "Tamsulosin", "Tiotropium", "Tizanidine", "Torsemide", "Tramadol",
        "Trazodone", "Valsartan", "Vancomycin", "Venlafaxine", "Verapamil", "Vitamin D3", "Warfarin", "Zolpidem",
    )

    private fun norm(s: String) = s.trim().lowercase(Locale.US)

    /** On the built-in list or the patient's medication list (by name, ignoring case). */
    fun drugKnown(name: String, patientMeds: List<String>): Boolean {
        val n = norm(name)
        return DRUGS.any { norm(it) == n } || patientMeds.any { norm(it) == n }
    }

    /** Search-as-you-type matches: the patient's own drugs first, names starting with the text before the rest. */
    fun drugMatches(text: String, patientMeds: List<String>): List<String> {
        val t = norm(text)
        if (t.length < 2) return emptyList()
        val all = (patientMeds + DRUGS).distinctBy { norm(it) }
        val starts = all.filter { norm(it).startsWith(t) }
        val contains = all.filter { norm(it).contains(t) && it !in starts }
        return (starts + contains).filterNot { norm(it) == t }.take(6)
    }

    fun s(o: JSONObject, k: String): String? = if (!o.has(k) || o.isNull(k)) null else o.optString(k).trim().ifBlank { null }

    private fun cap(s: String) = s.replaceFirstChar { it.titlecase(Locale.US) }

    private fun plural(n: String, unit: String) = if (n == "1") unit.removeSuffix("s") else unit

    /** The request a form makes: item, details, reason, and what's still blank (the message shows "___" for those). */
    fun build(o: JSONObject): Recommendation? {
        val type = s(o, "type") ?: OTHER
        val why = s(o, "why")
        return when (type) {
            MED -> {
                val drug = s(o, "drug") ?: return null
                val dose = s(o, "dose")?.let { d -> listOfNotNull(d, s(o, "unit")).joinToString(" ") }
                val dur = when {
                    s(o, "dur_unit") == "ongoing" -> "ongoing"
                    s(o, "dur") != null -> "for ${s(o, "dur")} ${plural(s(o, "dur")!!, s(o, "dur_unit") ?: "days")}"
                    else -> null
                }
                val details = listOfNotNull(dose, s(o, "route"), s(o, "freq"), dur).joinToString(" ").ifBlank { null }
                val missing = listOfNotNull(
                    if (dose == null) "dose" else null, if (s(o, "route") == null) "route" else null,
                    if (s(o, "freq") == null) "how often" else null, if (dur == null) "how long" else null,
                )
                Recommendation(cap(drug), details, why, missing, type = type, form = o.toString())
            }
            SERVICE -> {
                val service = s(o, "item") ?: return null
                val per = s(o, "per_week")
                val weeks = s(o, "weeks")
                val schedule = listOfNotNull(
                    per?.let { "$it ${plural(it, "visits")} a week" },
                    weeks?.let { "for $it ${plural(it, "weeks")}" },
                ).joinToString(" ").ifBlank { null }
                val details = listOfNotNull(schedule, s(o, "help_with")?.let { "to help with $it" }).joinToString(", ").ifBlank { null }
                val missing = listOfNotNull(if (per == null) "visits per week" else null, if (weeks == null) "how many weeks" else null)
                Recommendation(cap(service), details, why, missing, type = type, form = o.toString())
            }
            else -> {
                val item = s(o, "item") ?: return null
                Recommendation(cap(item), s(o, "details"), why, emptyList(), type = type, form = o.toString())
            }
        }
    }

    /** The drug check's result as the card shows it: a question (marked Check) and maybe a "Did you mean" name. */
    fun rxQuestion(drug: String?, rx: String?): Pair<String, String?>? = when {
        drug == null || rx == null -> null
        rx.startsWith("suggest:") -> {
            val name = cap(rx.removePrefix("suggest:"))
            "\"$drug\" isn't in the national drug list (RxNorm). Did you mean $name?" to name
        }
        rx == "notfound" -> "\"$drug\" isn't in the national drug list (RxNorm). Check the spelling." to null
        rx.startsWith("route:") -> {
            val valid = rx.removePrefix("route:")
            "That route isn't one this drug comes in (RxNorm lists: $valid). Check the route." to null
        }
        rx == "offline" -> "Couldn't check the drug name (no connection). Check the spelling. It's checked again when you're back online." to null
        else -> null   // list | ok | confirmed
    }

    /** A starting form for a request the AI charted, from its type and fields; values not on a list are left blank. */
    fun fromAi(r: Recommendation): JSONObject {
        val ai = r.form?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val type = r.type ?: guessType(r.item)
        val o = JSONObject().put("type", type).put("why", r.rationale ?: "")
        fun pick(k: String, options: List<String>) = s(ai, k)?.let { v -> options.firstOrNull { norm(it) == norm(v) } }
        when (type) {
            MED -> {
                if (!r.item.startsWith("Unidentified", ignoreCase = true)) o.put("drug", r.item)
                // The card's own words fill whatever the AI's fields don't (older charts have no fields at all).
                val text = r.details ?: ""
                listOf("dose", "unit", "route", "frequency", "duration").forEach { k ->
                    if (s(ai, k) == null) parseMed(text)[k]?.let { ai.put(k, it) }
                }
                s(ai, "dose")?.takeIf { it.matches(Regex("""[\d.]+""")) }?.let { o.put("dose", it) }
                pick("unit", UNITS)?.let { o.put("unit", it) }
                pick("route", ROUTES)?.let { o.put("route", it) }
                pick("frequency", FREQS)?.let { o.put("freq", it) }
                s(ai, "duration")?.let { d ->
                    Regex("""(\d+)\s*(day|week|month)""", RegexOption.IGNORE_CASE).find(d)?.let { m ->
                        o.put("dur", m.groupValues[1]).put("dur_unit", m.groupValues[2].lowercase(Locale.US) + "s")
                    } ?: if (d.contains("ongoing", true)) o.put("dur_unit", "ongoing") else null
                }
            }
            SERVICE -> {
                o.put("item", SERVICES.firstOrNull { norm(it) == norm(r.item) } ?: r.item)
                // "twice a week for four weeks, to help with bathing" fills the boxes the AI's fields don't.
                val t = norm(r.details ?: "")
                val nums = mapOf("once" to "1", "one" to "1", "twice" to "2", "two" to "2", "three" to "3", "four" to "4",
                    "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10", "twelve" to "12")
                fun n(w: String) = nums[w] ?: w.takeIf { it.all(Char::isDigit) }
                if (s(ai, "per_week") == null) {
                    Regex("""(\d+|once|twice|one|two|three|four|five|six|seven)\s*(?:times|visits?|x)?\s*(?:a|per|/)\s*week""")
                        .find(t)?.let { m -> n(m.groupValues[1])?.let { ai.put("per_week", it) } }
                }
                if (s(ai, "weeks") == null) {
                    Regex("""for\s+(\d+|one|two|three|four|five|six|seven|eight|nine|ten|twelve)\s+weeks?""")
                        .find(t)?.let { m -> n(m.groupValues[1])?.let { ai.put("weeks", it) } }
                }
                if (s(ai, "help_with") == null) {
                    Regex("""help(?:ing)?\s+with\s+(.+)$""").find(t)?.let { m -> ai.put("help_with", m.groupValues[1].trim().trimEnd('.')) }
                }
                s(ai, "per_week")?.let { o.put("per_week", it) }
                s(ai, "weeks")?.let { o.put("weeks", it) }
                s(ai, "help_with")?.let { o.put("help_with", it) }
            }
            else -> {
                o.put("item", r.item)
                r.details?.let { o.put("details", it) }
            }
        }
        return o
    }

    /** Reads dose, unit, route, how often and how long out of words like "40 mg by mouth daily" or "2 puffs inhaled BID". */
    fun parseMed(text: String): Map<String, String> {
        val t = " " + text.lowercase(Locale.US) + " "
        val out = HashMap<String, String>()
        Regex("""(\d+(?:\.\d+)?)\s*(milligrams?|micrograms?|mg|mcg|g|units?|ml|tablets?|tabs?|puffs?|drops?|l/min)\b""").find(t)?.let { m ->
            out["dose"] = m.groupValues[1]
            out["unit"] = when (val u = m.groupValues[2]) {
                "unit" -> "units"
                "ml" -> "mL"
                "milligram", "milligrams" -> "mg"
                "micrograms", "microgram" -> "mcg"
                "tablet", "tab", "tabs" -> "tablets"
                "puff" -> "puffs"
                "drop" -> "drops"
                "l/min" -> "L/min"
                else -> u
            }
        }
        fun has(vararg words: String) = words.any { Regex("""(?<![a-z])${Regex.escape(it)}(?![a-z])""").containsMatchIn(t) }
        out["route"] = when {
            has("nasal cannula") -> "nasal cannula"
            has("by mouth", "po", "p.o.", "orally", "oral") -> "by mouth"
            has("subcut", "subcutaneous", "subcutaneously", "subq", "sub-q", "sq") -> "subcut"
            has("im", "intramuscular") -> "IM"
            has("iv", "intravenous", "intravenously") -> "IV"
            has("nebulized", "nebulizer", "neb") -> "nebulized"
            has("inhaled", "inhaler") -> "inhaled"
            has("sublingual", "sl") -> "sublingual"
            has("transdermal", "patch") -> "transdermal"
            has("topical", "topically") -> "topical"
            has("eye drops", "ophthalmic") -> "eye drops"
            has("ear drops", "otic") -> "ear drops"
            has("rectal", "rectally", "pr") -> "rectal"
            has("nasal", "intranasal") -> "nasal"
            else -> ""
        }
        val every = Regex("""(?:every|q)\s*(4|6|8|12)\s*(?:hours?|hrs?|h)\b""").find(t)?.groupValues?.get(1)
        out["frequency"] = when {
            every != null -> "every $every hours"
            has("twice daily", "twice a day", "two times a day", "bid", "b.i.d.") -> "twice daily"
            has("three times daily", "three times a day", "tid", "t.i.d.") -> "three times daily"
            has("four times daily", "four times a day", "qid", "q.i.d.") -> "four times daily"
            has("at bedtime", "nightly", "hs", "qhs") -> "at bedtime"
            has("as needed", "prn") -> "as needed"
            has("weekly", "once a week") -> "weekly"
            has("continuous", "continuously") -> "continuous"
            has("daily", "once daily", "once a day", "every day", "qd", "every morning") -> "once daily"
            else -> ""
        }
        val dur = Regex("""for\s+(\d+)\s*(day|week|month)s?\b""").find(t)
        if (dur != null) {
            out["duration"] = "${dur.groupValues[1]} ${dur.groupValues[2]}s"
        } else if (has("ongoing", "indefinitely", "long term", "long-term")) {
            out["duration"] = "ongoing"
        }
        return out.filterValues { it.isNotBlank() }
    }

    fun guessType(item: String): String {
        val n = norm(item)
        return when {
            EQUIPMENT.any { norm(it) == n } -> EQUIP
            SERVICES.any { norm(it) == n } -> SERVICE
            DRUGS.any { norm(it) == n } || n.startsWith("unidentified medication") -> MED
            else -> OTHER
        }
    }
}

/** Checks a drug name with the National Library of Medicine's RxNorm service. Only the drug name is sent. */
object RxNorm {
    private val routeCache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    /** The routes this drug comes in (from its RxNorm dose forms), or null if the name isn't found or there's no connection. */
    fun routes(name: String): List<String>? {
        val key = name.trim().lowercase(Locale.US)
        if (key.length < 3) return null
        routeCache[key]?.let { return it }
        return try {
            val q = URLEncoder.encode(name.trim(), "UTF-8")
            val ids = JSONObject(get("https://rxnav.nlm.nih.gov/REST/rxcui.json?name=$q&search=2"))
                .optJSONObject("idGroup")?.optJSONArray("rxnormId")
            if (ids == null || ids.length() == 0) return null
            val groups = JSONObject(get("https://rxnav.nlm.nih.gov/REST/rxcui/${ids.getString(0)}/related.json?tty=DFG+DF"))
                .optJSONObject("relatedGroup")?.optJSONArray("conceptGroup") ?: return null
            val forms = (0 until groups.length()).flatMap { i ->
                val props = groups.optJSONObject(i)?.optJSONArray("conceptProperties") ?: return@flatMap emptyList<String>()
                (0 until props.length()).mapNotNull { j -> props.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() } }
            }
            RequestForm.routesFromForms(forms).ifEmpty { null }?.also { routeCache[key] = it }
        } catch (e: Exception) {
            null
        }
    }

    /** "ok" (a real drug or brand), "suggest:<name>", "notfound", or "offline" (couldn't reach it). */
    fun check(name: String): String = try {
        val q = URLEncoder.encode(name.trim(), "UTF-8")
        val ids = JSONObject(get("https://rxnav.nlm.nih.gov/REST/rxcui.json?name=$q&search=2"))
            .optJSONObject("idGroup")?.optJSONArray("rxnormId")
        if (ids != null && ids.length() > 0) {
            "ok"
        } else {
            val list = JSONObject(get("https://rxnav.nlm.nih.gov/REST/spellingsuggestions.json?name=$q"))
                .optJSONObject("suggestionGroup")?.optJSONObject("suggestionList")?.optJSONArray("suggestion")
            if (list != null && list.length() > 0) "suggest:" + list.getString(0) else "notfound"
        }
    } catch (e: Exception) {
        "offline"
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 6000
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
