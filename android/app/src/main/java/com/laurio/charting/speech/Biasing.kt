package com.laurio.charting.speech

import java.util.Locale

/**
 * Words the speech recognizer should expect on a visit (Android 13+ RecognizerIntent.EXTRA_BIASING_STRINGS).
 * A general-purpose recognizer leans toward common words, so "Rosa Del-" became "Roosevelt" and "Lovenox" became
 * "love knocks". Telling it the patient's name, her medications (generic and brand) and common charting terms
 * should pull it toward the right words. Not every recognizer honors the list.
 */
object Biasing {

    /** Brand or spoken names nurses use for generics on the seed patients' lists, and common home health drugs. */
    private val BRANDS = mapOf(
        "furosemide" to listOf("Lasix"),
        "enoxaparin" to listOf("Lovenox"),
        "insulin glargine" to listOf("Lantus", "Basaglar"),
        "oxycodone" to listOf("the oxy", "Roxicodone"),
        "tiotropium" to listOf("Spiriva"),
        "albuterol" to listOf("ProAir", "Ventolin"),
        "metoprolol" to listOf("Lopressor", "Toprol"),
        "acetaminophen" to listOf("Tylenol"),
        "potassium chloride" to listOf("K-Dur", "Klor-Con", "potassium"),
        "apixaban" to listOf("Eliquis"),
        "warfarin" to listOf("Coumadin"),
        "metformin" to listOf("Glucophage"),
        "lisinopril" to listOf("Zestril"),
        "ipratropium-albuterol" to listOf("DuoNeb"),
        "budesonide-formoterol" to listOf("Symbicort"),
        "fluticasone-salmeterol" to listOf("Advair"),
    )

    /** Charting words a general model tends to mishear ("saris" for serous, "canola" for cannula). */
    private val TERMS = listOf(
        "member number", "MBR", "date of birth",
        "blood pressure", "pulse", "respirations", "sat", "room air", "nasal cannula", "liters", "tympanic", "oral",
        "weight", "fasting sugar", "as needed", "PRN", "twice a day", "at bedtime",
        "serous", "serosanguineous", "purulent", "scant", "moderate", "drainage", "dressing",
        "staples", "edges approximated", "periwound", "erythema", "redness", "granulation", "slough", "eschar",
        "pitting edema", "crackles", "wheezes", "rhonchi", "diminished", "bases", "upper lobes",
        "toe-touch weight bearing", "walker", "standby assist", "incision",
        "nebulizer", "prednisone", "stool softener", "physical therapy", "home health aide",
    )

    fun words(firstName: String?, lastName: String?, medications: List<String>, physicians: List<String>): ArrayList<String> {
        val out = LinkedHashSet<String>()
        if (!firstName.isNullOrBlank()) out += firstName
        if (!lastName.isNullOrBlank()) out += lastName
        if (!firstName.isNullOrBlank() && !lastName.isNullOrBlank()) out += "$firstName $lastName"
        physicians.filter { it.isNotBlank() }.forEach { out += it }
        medications.filter { it.isNotBlank() }.forEach { med ->
            out += med
            BRANDS[med.lowercase(Locale.US)]?.let { out += it }
        }
        BRANDS.values.flatten().forEach { out += it }
        out += TERMS
        return ArrayList(out)
    }
}
