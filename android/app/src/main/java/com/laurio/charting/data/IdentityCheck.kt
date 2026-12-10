package com.laurio.charting.data

/**
 * Compares what the nurse said aloud with the patient's record. Runs on the phone, no AI.
 * Ported from version 1's identityStatus (visit-app.html).
 */
object IdentityCheck {

    private fun norm(s: String?) = (s ?: "").lowercase().replace(Regex("[^a-z0-9]"), "")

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

        if (hasName) {
            val n = norm(saidName)
            if (!(n.contains(norm(header.firstName)) && n.contains(norm(header.lastName)))) {
                issues += "Name said: “$saidName”. Record: ${header.firstName} ${header.lastName}"
            }
        }
        if (hasDob && saidDob != header.dobIso) {
            issues += "Birth date said: ${Repository.fmtDate(saidDob)}. Record: ${header.dob}"
        }
        if (hasMember && norm(saidMember) != norm(header.memberId)) {
            issues += "Member # said: $saidMember. Record: ${header.memberId ?: "none on file"}"
        }

        if (issues.isNotEmpty()) return IdentityResult(IdentityResult.State.MISMATCH, issues = issues)
        if (hasName && hasDob) return IdentityResult(IdentityResult.State.OK, memberMatched = hasMember)
        val need = buildList {
            if (!hasName) add("name")
            if (!hasDob) add("birth date")
        }
        return IdentityResult(IdentityResult.State.PENDING, need = need)
    }
}
