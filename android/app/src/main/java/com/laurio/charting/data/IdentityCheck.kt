package com.laurio.charting.data

/**
 * Compares what the nurse said aloud with the patient's record. Runs on the phone, no AI.
 * Ported from version 1's identityStatus (visit-app.html).
 */
object IdentityCheck {

    private fun norm(s: String?) = (s ?: "").lowercase().replace(Regex("[^a-z0-9]"), "")

    /**
     * Member numbers compare by their digits: the record is "MBR-5520-1187", but the nurse (and the AI) may say
     * or write it with or without the "MBR" prefix and dashes. Any other letters must still match.
     */
    private fun sameMember(said: String?, record: String?): Boolean {
        val a = norm(said)
        val b = norm(record)
        if (a == b) return true
        val digitsA = a.filter { it.isDigit() }
        val digitsB = b.filter { it.isDigit() }
        if (digitsA.isEmpty() || digitsA != digitsB) return false
        val lettersA = a.filter { it.isLetter() }
        val lettersB = b.filter { it.isLetter() }
        return lettersA.isEmpty() || lettersA == lettersB
    }

    fun check(
        header: PatientHeader,
        saidName: String?,
        saidDob: String?,
        saidMember: String?,
    ): IdentityResult {
        val hasName = !saidName.isNullOrBlank()
        val hasDob = !saidDob.isNullOrBlank()
        val hasMember = !saidMember.isNullOrBlank()
        val issues = mutableListOf<String>()
        var nameOrDobWrong = false

        if (hasName) {
            val n = norm(saidName)
            if (!(n.contains(norm(header.firstName)) && n.contains(norm(header.lastName)))) {
                issues += "Name said: “$saidName”. Record: ${header.firstName} ${header.lastName}"
                nameOrDobWrong = true
            }
        }
        if (hasDob && saidDob != header.dobIso) {
            issues += "Birth date said: ${Repository.fmtDate(saidDob)}. Record: ${header.dob}"
            nameOrDobWrong = true
        }
        if (hasMember && !sameMember(saidMember, header.memberId)) {
            issues += "Member # said: $saidMember. Record: ${header.memberId ?: "none on file"}"
        }

        if (issues.isNotEmpty()) {
            return IdentityResult(IdentityResult.State.MISMATCH, issues = issues, memberOnly = !nameOrDobWrong)
        }
        if (hasName && hasDob) return IdentityResult(IdentityResult.State.OK, memberMatched = hasMember)
        val need = buildList {
            if (!hasName) add("name")
            if (!hasDob) add("birth date")
        }
        return IdentityResult(IdentityResult.State.PENDING, need = need)
    }
}
