package com.qualityverifier.server.routes

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RegisterRequest(
    @SerialName("invite_code") val inviteCode: String = "",
    /** E.164, e.g. +256700123456. The sign-in identifier. */
    val phone: String = "",
    val password: String = "",
    val name: String = "",
    /** "individual" or "business". */
    @SerialName("account_type") val accountType: String = "",
    @SerialName("business_name") val businessName: String? = null,
    /** Only when they are at the business as they register. All three or none. */
    val latitude: Double? = null,
    val longitude: Double? = null,
    @SerialName("accuracy_m") val accuracyMetres: Double? = null,
    @SerialName("user_agent") val userAgent: String? = null,
)

@Serializable
data class SignInRequest(
    val phone: String = "",
    val password: String = "",
    @SerialName("user_agent") val userAgent: String? = null,
)

@Serializable
data class RefreshRequest(
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("user_agent") val userAgent: String? = null,
)

@Serializable
data class TokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Long,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("user_id") val userId: String,
    /** A Kagua account on a shop's tablet (V39, row 12). An app before v0.7.0 ignores it. */
    @SerialName("shop_mode") val shopMode: Boolean = false,
)

@Serializable
data class MeResponse(
    @SerialName("user_id") val userId: String,
    val name: String?,
    @SerialName("account_type") val accountType: String?,
    @SerialName("business_name") val businessName: String?,
    /**
     * True for one of our own evaluators.
     *
     * On /v1/me rather than in the token response: the phone asks once after signing in
     * and caches it, and putting it in a JWT would mean a tester promoted from the portal
     * kept the old answer until their token expired.
     */
    @SerialName("is_tester") val isTester: Boolean = false,
    /**
     * True when the account has not agreed to both parts of its app's current terms.
     * Reported whether or not the server refuses it yet, so a phone collects agreements
     * before the gate goes on. Always false for an app with no terms (Kagua today).
     */
    @SerialName("terms_required") val termsRequired: Boolean = false,
    /** The current terms and where to read each language. Null for an app with no terms. */
    val terms: MeTerms? = null,
    /** Whether the newest transfer row is an agreement. Settings offers withdrawal only then. */
    @SerialName("transfer_agreed") val transferAgreed: Boolean = false,
    /**
     * Whether the newest rows for the two M-Pesa questions (V29) are agreements. Fundi Bora
     * reads them after a reinstall or on a second phone, so it does not ask again, and an
     * older build ignores them. Always false for Kagua.
     */
    @SerialName("mpesa_read_agreed") val mpesaReadAgreed: Boolean = false,
    @SerialName("mpesa_send_agreed") val mpesaSendAgreed: Boolean = false,
    /**
     * A Kagua account on a shop's tablet (V39, row 12): the phone keeps no customer's
     * assessment, shows no history and no Share, and asks for the password before the
     * owner's controls. Fixed at registration by the invite code. An older build ignores it.
     */
    @SerialName("shop_mode") val shopMode: Boolean = false,
    /**
     * The account's own number, E.164, as stored. Fundi Bora's studio form refuses it
     * (row 52), so the phone keeps a copy; it is the number the person signed in with, so
     * nothing here is new to them. Older builds ignore it.
     */
    val phone: String? = null,
)

/** The terms an account must agree to, on `/v1/me` rather than the config route, which uses no database. */
@Serializable
data class MeTerms(
    val version: String,
    /** English first. Each language's own file, with the hash the agreement must send back. */
    val languages: List<MeTermsLanguage>,
)

@Serializable
data class MeTermsLanguage(
    val language: String,
    val sha256: String,
    /** Relative to the server's root, e.g. `terms/fundi/2026-11/en`. */
    val path: String,
)

/** `POST /v1/me/consents`: both boxes, for the text that was shown. */
@Serializable
data class ConsentRequest(
    val version: String = "",
    val language: String = "",
    @SerialName("text_sha256") val textSha256: String = "",
    /** Exactly `terms` and `transfer`: the screen sends both or nothing. */
    val kinds: List<String> = emptyList(),
)

/** `POST /v1/me/consents/withdrawal`. Only `transfer` can be withdrawn. */
@Serializable
data class WithdrawalRequest(val kind: String = "")

@Serializable
data class ErrorResponse(val error: String, val detail: String? = null)

/**
 * `GET /v1/auth/config`: one app's versions. Under `/v1/auth` because, like sign-in, the
 * phone reads it before it has an account, so it takes no token.
 */
@Serializable
data class AppConfigResponse(
    /** The newest versionCode released. An older install shows the update banner. */
    val latest: Int,
    /** The oldest versionCode served. An older install is blocked and answered 426. */
    val minimum: Int,
    /** The release page the Download button opens. */
    @SerialName("download_url") val downloadUrl: String,
)

/**
 * Validation, separated from the route so it can be tested without a server or a
 * database. Returns the first problem rather than collecting them: these are four
 * fields on a form the app itself controls, and a client that sends a bad one has a
 * bug rather than a user who needs a helpful list.
 */
fun RegisterRequest.validate(): String? = when {
    inviteCode.isBlank() -> "invite_code is required"
    validatePhone(phone) != null -> validatePhone(phone)
    // Length only, no composition rules. Forcing a symbol and a digit produces
    // Password1! and a sticky note; length is what actually costs an attacker.
    password.length < 8 -> "password must be at least 8 characters"
    password.length > 200 -> "password is too long"
    name.isBlank() -> "name is required"
    name.length > 120 -> "name is too long"
    accountType !in setOf("individual", "business") ->
        "account_type must be individual or business"
    accountType == "business" && businessName.isNullOrBlank() ->
        "business_name is required for a business account"
    businessName != null && businessName.length > 200 -> "business_name is too long"
    // A partial fix is not a fix. Accepting two of the three would store a point whose
    // accuracy we do not know, which is the one thing the accuracy column exists to
    // prevent.
    listOfNotNull(latitude, longitude, accuracyMetres).size !in setOf(0, 3) ->
        "latitude, longitude and accuracy_m must be sent together or not at all"
    latitude != null && latitude !in -90.0..90.0 -> "latitude out of range"
    longitude != null && longitude !in -180.0..180.0 -> "longitude out of range"
    accuracyMetres != null && accuracyMetres <= 0 -> "accuracy_m must be positive"
    // 5km is not a location, it is a district. Storing it would let a later "workshops
    // near me" put a shop on the wrong side of Nairobi.
    accuracyMetres != null && accuracyMetres > 5000 -> "accuracy_m is too coarse to store"
    else -> null
}

/**
 * E.164 only. Deliberately strict rather than forgiving: accepting "0700123456" and
 * guessing the country would silently create two accounts for one person the first
 * time somebody typed it the other way, and a phone number is the sign-in identifier.
 * libphonenumber should replace this before anything wider than a pilot.
 */
fun validatePhone(phone: String): String? = when {
    phone.isBlank() -> "phone is required"
    !phone.startsWith("+") -> "phone must be in international format, starting with +"
    !Regex("""^\+[1-9]\d{7,14}$""").matches(phone) -> "phone is not a valid number"
    else -> null
}

/**
 * The number in the one form it is stored in, applied to whatever arrives at register and
 * at sign-in, before validation and before any lookup.
 *
 * Mirrors V21__phone_e164.sql rule for rule: the migration rewrote the stored numbers this
 * way, so a person who registered as +2540712… and types that again must land on the row
 * now holding +254712…. Change one and the other has to change with it.
 *
 * The "two accounts for one person" risk validatePhone guards against comes from guessing
 * differently on different paths. Guessing Kenya for a leading 0 is safe here only because
 * both paths run this same function, and the study is in Kenya. libphonenumber is the
 * general answer once numbers from elsewhere matter.
 */
fun normalisePhone(raw: String): String {
    val stripped = raw.replace(PHONE_SEPARATORS, "")
    val international = when {
        stripped.matches(Regex("""00[1-9]\d*""")) -> "+" + stripped.substring(2)
        stripped.matches(Regex("""0\d{9}""")) -> "+254" + stripped.substring(1)
        stripped.matches(Regex("""254\d{9}""")) -> "+$stripped"
        else -> stripped
    }
    // The prefilled +254 followed by the number as people say it, 0712…: second, so it
    // also catches 002540712… once the first step has made it +2540712….
    return Regex("""^\+2540(\d{9})$""").replace(international) { "+254" + it.groupValues[1] }
}

/**
 * What [normalisePhone] removes before anything else: spaces, brackets, dots and hyphens.
 * Java's `\s` is the six ASCII spaces only (space, tab, line feed, vertical tab, form feed,
 * carriage return), which V45 names one by one in SQL. Internal so MigrationsTest can hold
 * the two together.
 */
internal val PHONE_SEPARATORS = Regex("""[\s().-]""")

/**
 * Whether [raw] is a phone number, whole or in part, as an admin types one into the portal's
 * Users search (row 73): once the characters [normalisePhone] removes are gone, one or more
 * digits with an optional leading `+`. "0712 345 678", "+254712345678" and "0712" are;
 * "Wanjiru" and "2020 Furniture" are not.
 *
 * One rule decides both what the search sends to the database ([normalisePhone] first) and
 * what the audit trail records ("searched by phone number", never the digits), so the two
 * cannot disagree. V45 applied the same rule in SQL to the searches recorded before it; a
 * later change to the rule needs its own migration for the lines recorded under this one.
 */
fun isPhoneShaped(raw: String): Boolean =
    raw.replace(PHONE_SEPARATORS, "").matches(Regex("""\+?\d+"""))

fun SignInRequest.validate(): String? = when {
    phone.isBlank() -> "phone is required"
    password.isBlank() -> "password is required"
    else -> null
}
