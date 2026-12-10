# Sample Visit Scripts

One complete visit per patient, start to finish, six lines each. These are the "happy path" visits.
The six edge-case tests in `Charting App Test Scripts.docx` stay as they are.

**How to use them**
- **Version 2 (Android), from Phase 2:** the Dictate tab's **Sample line** button fills these in one line at a time
  (`android/app/src/main/assets/samples/visit_scripts.json`). From Phase 3, read them aloud through the earbud instead.
- **Version 1 (web page):** Dorothy's script is already built in. For Harold and Rosa, say the lines with the keyboard mic.
- Say them at normal speed. Each script includes one deliberate test: a correction, a med problem, or a missing detail.

All patients are fictional.

---

## Dorothy Alvarez (9:00) · CHF, venous ulcer R calf · Dr. Priya Raman

Same six lines as version 1's built-in sample.

1. "Good morning, I'm Jordan from home health. Let me verify, your name is Dorothy Alvarez? Great. And your birthday, March 14th 1948. Member number M B R 7 7 3 1 0 4 2 9. Okay."
2. "Blood pressure sitting left arm 138 over 82. Heart rate 84 regular. Resp 20. Temp 98.2 oral. Sat 94 percent on room air. Weight today 171.4, last visit was 168.8. Sugar this morning per her log 146."
3. "Lungs, fine crackles both bases. She's sleeping on two pillows now, was one. Left ankle plus two pitting edema, right is the same. Was plus one Monday. Actually let me retake that blood pressure. Sitting 142 over 84."
4. "She says she skipped her Lasix Monday and Tuesday, didn't want to keep getting up while her daughter's at work. Metoprolol, lisinopril, metformin and the potassium she's taking. No Tylenol the last two days."
5. "Wound right posterior calf, 2.8 by 1.9 by 0.2 centimeters, eighty percent granular, twenty percent slough, moderate serous drainage, no odor. Cleansed with saline, calcium alginate and foam border. Pain three out of ten at the wound, better when she elevates it."
6. "Taught her and the daughter on the phone about daily weights, the two pound rule and low salt. She told me back when to call us. We need to order you oxygen, two liters as needed for shortness of breath. I'm also going to ask the doctor about some morphine for the breathing. And let's get you a bath aide three times a week."

**Expected**
- [ ] ID verified (name, birth date, member number).
- [ ] BP sitting **142/84**, not 138/82; Corrections lists the change.
- [ ] Weight 171.4, flagged: +2.6 lb since last visit.
- [ ] Edema "+2 bilateral ankles" (the "right is the same" resolves to both).
- [ ] Respiratory: fine crackles both bases; orthopnea, 2 pillows.
- [ ] Furosemide (Lasix) **Discrepancy**: skipped Monday and Tuesday, with the reason. Other four Taking; acetaminophen PRN, none in 2 days.
- [ ] Wound: 2.8 × 1.9 × 0.2 cm, bed, drainage, treatment; pain 3/10 at the wound.
- [ ] Teaching: patient and daughter, teach-back given.
- [ ] Physician tab, three requests to Dr. Raman: oxygen 2 L PRN; morphine with **Needs: dose, route, frequency**; bath aide 3x/week. None appears as a chart observation.

---

## Harold Kim (11:30) · COPD, post-pneumonia · Dr. Marcus Webb

1. "Good morning Mr. Kim, it's Jordan from home health. Can you confirm your name for me? Harold Kim. And your birthday, November 2nd, 1940. Member number M B R 5 5 2 0 1 1 8 7. Thank you."
2. "Blood pressure sitting right arm 132 over 78. Heart rate 92 regular. Respirations 22. Temp 98.6 oral. Sat 90 percent on room air. Weight 149.8, he says it was 151 last week."
3. "Lungs, scattered expiratory wheezes both upper lobes, diminished at the bases. Productive cough, small amount of white sputum. Short of breath walking to the kitchen, about 20 feet, using pursed lip breathing."
4. "Meds. Spiriva every morning, he's got that down. Albuterol, he says he's using it five or six times a day, more than usual. Prednisone 10 milligrams, he's on day four of the taper per his pill box."
5. "Teaching, went over inhaler technique. He wasn't holding his breath after the Spiriva, so I showed him again and he demonstrated it back correctly. Reviewed when to call us: more shortness of breath, fever, or a change in sputum color."
6. "He lives alone and says he's having a hard time making meals because he gets winded. Let's ask Dr. Webb about home oxygen. I'd also like a home health aide twice a week for bathing, and a social work referral for Meals on Wheels."

**Expected**
- [ ] ID verified.
- [ ] Vitals: BP sitting 132/78, HR 92, RR 22, temp 98.6, **SpO₂ 90% room air** (flag), weight 149.8.
- [ ] The "151 last week" is context, not a second weight; it isn't charted as today's value.
- [ ] Respiratory: wheezes both upper lobes, diminished bases, productive cough with white sputum, dyspnea at about 20 ft, pursed-lip breathing.
- [ ] Tiotropium (Spiriva) Taking. Albuterol PRN flagged: using 5 to 6 times a day, more than usual. Prednisone Taking, 10 mg, day 4 of taper.
- [ ] Teaching: inhaler technique, teach-back correct after re-demonstration; when-to-call criteria.
- [ ] Psychosocial: lives alone, trouble preparing meals due to dyspnea.
- [ ] Physician tab, requests to Dr. Webb: home oxygen with **Needs: flow rate and when to use it**; aide 2x/week for bathing; social work referral for Meals on Wheels.

---

## Rosa Delgado (2:15) · Post-op R hip replacement, type 2 diabetes · Dr. Priya Raman

1. "Hi Rosa, it's Jordan from home health. Let's verify, your full name? Rosa Delgado. Date of birth June 21st, 1955. Member number M B R 6 6 0 4 3 3 1 2."
2. "Blood pressure sitting left arm 124 over 74, standing 118 over 72, no dizziness. Pulse 76 regular. Resp 16. Temp 98.4 oral. Sat 97 room air. Fasting sugar this morning 132 per her meter."
3. "Right hip incision, 14 centimeters, staples intact, edges approximated. Mild redness about one centimeter along the lower end, scant serous drainage on the old dressing, no odor. Covered with a dry dressing. Pain four out of ten at the incision, better after her pain pill."
4. "Walking about 75 feet with the walker, toe touch weight bearing on the right like ortho ordered. Needs standby assist getting off the toilet, it's too low. Her husband helps her in and out of the shower."
5. "Meds. Lovenox shot every morning, husband gives it, small bruise left side of the abdomen, otherwise sites look fine. Lantus 18 units at bedtime, taking it. The oxy, one tablet about twice a day, last dose this morning at seven. Last bowel movement was three days ago."
6. "Reviewed hip precautions and signs of infection, she repeated them back. I'd like to get her a raised toilet seat and a shower chair, and let's ask Dr. Raman about a stool softener, she's constipated on the oxycodone."

**Expected**
- [ ] ID verified.
- [ ] Vitals: BP sitting 124/74 and **standing 118/72** (both positions charted), HR 76, RR 16, temp 98.4, SpO₂ 97% room air, glucose 132.
- [ ] Wound: right hip surgical incision, length 14 cm only (**no width or depth invented**), staples intact, edges approximated; **mild redness** at the lower end flagged; scant serous drainage; dry dressing. Pain 4/10 at the incision.
- [ ] Musculoskeletal: walker, about 75 ft, toe-touch weight bearing right; standby assist for toilet transfers.
- [ ] Meds: Enoxaparin (Lovenox) Taking, given by husband, small bruise at site. Insulin glargine (Lantus) Taking, 18 units. Oxycodone (the oxy) PRN, about twice a day.
- [ ] GI: last BM 3 days ago, constipation.
- [ ] Teaching: hip precautions and infection signs, teach-back given.
- [ ] Physician tab, requests to Dr. Raman: raised toilet seat; shower chair; stool softener with **Needs: which medication, dose, frequency**.
