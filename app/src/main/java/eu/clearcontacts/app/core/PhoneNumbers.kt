package eu.clearcontacts.app.core

/**
 * [raw] in the form in which phone numbers are compared: without separators, and with the country
 * code if the number was written with one (+49, 0049) or with the leading 0 that stands for
 * [countryCode], the caller's own. Numbers without any prefix stay as they are. Not for dialling.
 */
fun phoneKey(raw: String, countryCode: String): String {
    // "+49 (0)151": that 0 is only dialled inside the country.
    val start = raw.trimStart(' ', '(')
    val written = if (start.startsWith("+") || start.startsWith("00")) raw.replace("(0)", "") else raw
    val compact = buildString {
        written.forEach { char ->
            when {
                char == '+' -> if (isEmpty()) append(char)
                // Also turns digits of other scripts into 0..9.
                char.isDigit() -> append(char.digitToInt())
                char.isLetter() || char == '*' || char == '#' -> append(char.lowercaseChar())
            }
        }
    }
    val international = when {
        compact.startsWith("+") -> compact.drop(1)
        compact.startsWith("00") -> compact.drop(2)
        compact.startsWith("0") && countryCode.isNotEmpty() -> return "+" + countryCode + compact.drop(1)
        else -> return compact
    }
    val own = countryCode.isNotEmpty() && international.startsWith(countryCode)
    return "+" + if (own) countryCode + international.drop(countryCode.length).removePrefix("0") else international
}

/**
 * What two written numbers have in common if they are the same: [phoneKey], and what is dialled after a pause (`,` or `;`),
 * such as an extension, as it is written. A text without any number stays as it is.
 */
fun phoneValue(raw: String, countryCode: String): String {
    val pause = raw.indexOfAny(charArrayOf(',', ';')).let { if (it < 0) raw.length else it }
    val key = phoneKey(raw.substring(0, pause), countryCode)
    return if (key.isEmpty()) raw else key + raw.substring(pause)
}

/** The region whose country code a leading 0 stands for: that of the SIM card, else that of the language. */
fun homeRegion(simRegion: String?, languageRegion: String): String =
    if (simRegion.isNullOrBlank()) languageRegion else simRegion

/** The country code of [region] (ISO 3166, such as DE), or "" if it is unknown. */
fun countryCodeOf(region: String): String = codeByRegion[region.uppercase()].orEmpty()

internal val codeByRegion: Map<String, String> by lazy {
    COUNTRY_CODES.split(";").flatMap { entry ->
        val parts = entry.trim().split(Regex("\\s+"))
        parts.drop(1).map { region -> region to parts.first() }
    }.toMap()
}

/** Country code, then its regions (ITU E.164, in the order of Google's libphonenumber). */
private const val COUNTRY_CODES = """
    1 US AG AI AS BB BM BS CA DM DO GD GU JM KN KY LC MP MS PR SX TC TT VC VG VI; 7 RU KZ; 20 EG; 27 ZA; 30 GR;
    31 NL; 32 BE; 33 FR; 34 ES; 36 HU; 39 IT VA; 40 RO; 41 CH; 43 AT; 44 GB GG IM JE; 45 DK; 46 SE; 47 NO SJ; 48 PL;
    49 DE; 51 PE; 52 MX; 53 CU; 54 AR; 55 BR; 56 CL; 57 CO; 58 VE; 60 MY; 61 AU CC CX; 62 ID; 63 PH; 64 NZ; 65 SG;
    66 TH; 81 JP; 82 KR; 84 VN; 86 CN; 90 TR; 91 IN; 92 PK; 93 AF; 94 LK; 95 MM; 98 IR; 211 SS; 212 MA EH; 213 DZ;
    216 TN; 218 LY; 220 GM; 221 SN; 222 MR; 223 ML; 224 GN; 225 CI; 226 BF; 227 NE; 228 TG; 229 BJ; 230 MU; 231 LR;
    232 SL; 233 GH; 234 NG; 235 TD; 236 CF; 237 CM; 238 CV; 239 ST; 240 GQ; 241 GA; 242 CG; 243 CD; 244 AO; 245 GW;
    246 IO; 247 AC; 248 SC; 249 SD; 250 RW; 251 ET; 252 SO; 253 DJ; 254 KE; 255 TZ; 256 UG; 257 BI; 258 MZ; 260 ZM;
    261 MG; 262 RE YT; 263 ZW; 264 NA; 265 MW; 266 LS; 267 BW; 268 SZ; 269 KM; 290 SH TA; 291 ER; 297 AW; 298 FO;
    299 GL; 350 GI; 351 PT; 352 LU; 353 IE; 354 IS; 355 AL; 356 MT; 357 CY; 358 FI AX; 359 BG; 370 LT; 371 LV;
    372 EE; 373 MD; 374 AM; 375 BY; 376 AD; 377 MC; 378 SM; 380 UA; 381 RS; 382 ME; 383 XK; 385 HR; 386 SI; 387 BA;
    389 MK; 420 CZ; 421 SK; 423 LI; 500 FK; 501 BZ; 502 GT; 503 SV; 504 HN; 505 NI; 506 CR; 507 PA; 508 PM; 509 HT;
    590 GP BL MF; 591 BO; 592 GY; 593 EC; 594 GF; 595 PY; 596 MQ; 597 SR; 598 UY; 599 CW BQ; 670 TL; 672 NF; 673 BN;
    674 NR; 675 PG; 676 TO; 677 SB; 678 VU; 679 FJ; 680 PW; 681 WF; 682 CK; 683 NU; 685 WS; 686 KI; 687 NC; 688 TV;
    689 PF; 690 TK; 691 FM; 692 MH; 850 KP; 852 HK; 853 MO; 855 KH; 856 LA; 880 BD; 886 TW; 960 MV; 961 LB; 962 JO;
    963 SY; 964 IQ; 965 KW; 966 SA; 967 YE; 968 OM; 970 PS; 971 AE; 972 IL; 973 BH; 974 QA; 975 BT; 976 MN; 977 NP;
    992 TJ; 993 TM; 994 AZ; 995 GE; 996 KG; 998 UZ
"""
