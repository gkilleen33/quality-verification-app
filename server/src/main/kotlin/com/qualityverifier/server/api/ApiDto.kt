package com.qualityverifier.server.api

import com.qualityverifier.domain.Audience
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * What the read-only API returns.
 *
 * Deliberately its own DTOs rather than reusing the phone's. Those are a wire format the
 * app depends on, and a research consumer pulling a dataset wants different things — full
 * identifiers, explicit nulls where a value is genuinely absent, and stability across app
 * releases. Sharing them would couple a published dataset to whatever the phone needed
 * next.
 *
 * Every timestamp is epoch milliseconds, matching the rest of the API rather than
 * introducing a second date convention for one consumer to get wrong.
 */
@Serializable
data class ApiPage<T>(
    val items: List<T>,
    /** True when another page exists. Cursor-free: offset paging is enough at this size. */
    @SerialName("has_more") val hasMore: Boolean,
    val limit: Int,
    val offset: Int,
)

@Serializable
data class ApiUser(
    val id: String,
    val phone: String?,
    val name: String?,
    @SerialName("account_type") val accountType: String?,
    /**
     * Which app this account is for: `buyer` or `fundi`.
     *
     * The first thing any analysis has to split on. A fundi working through a morning's
     * output and a buyer checking one table are different populations, and a figure
     * averaged over both describes neither. Do not confuse it with `account_type`, which
     * says whether a business lets walk-in customers use its handset.
     *
     * Read beside [phone]: from V38 one number may hold one account of each audience, so a
     * number can appear on two users.
     */
    val audience: String,
    @SerialName("business_name") val businessName: String?,
    /**
     * Where the business is, captured only if they registered while standing in it.
     *
     * Null is the common case and means "not captured" — never "no premises". The accuracy
     * is in metres and is not decoration: a fix good to 2km and one good to 5m are
     * indistinguishable in the coordinates, and only one of them supports any spatial
     * claim.
     */
    val latitude: Double?,
    val longitude: Double?,
    @SerialName("location_accuracy_m") val locationAccuracyM: Double?,
    @SerialName("is_tester") val isTester: Boolean,
    @SerialName("created_at") val createdAt: Long,
    val assessments: Int,
    /**
     * True when this account was closed by its owner.
     *
     * Its identifying columns are null in that case, and permanently so. Worth reading as
     * "these fields will never be filled in" rather than "not captured".
     */
    val deleted: Boolean,
    /**
     * A Kagua account on a shop's tablet (V39, row 12), set by its invite code at registration
     * and never changed. Its assessments are walk-in customers', not the owner's. Defaulted so
     * the field's arrival changes no caller.
     */
    @SerialName("shop_mode") val shopMode: Boolean = false,
    /**
     * For a Kagua shop account opened with Fundi Bora details (V43, row 53), the `id` of that
     * Fundi Bora account; null for every other account. Such an account has no `phone`, name or
     * business of its own. Kept after deletion: it joins two ids and names nobody.
     */
    @SerialName("shop_of_user_id") val shopOfUserId: String? = null,
)

@Serializable
data class ApiAssessment(
    val id: String,
    @SerialName("user_id") val userId: String?,
    @SerialName("item_type_id") val itemTypeId: String,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("message_count") val messageCount: Int,
    @SerialName("photo_count") val photoCount: Int,
    @SerialName("verdict_level_id") val verdictLevelId: String?,
    @SerialName("by_tester") val byTester: Boolean,
    @SerialName("has_tester_feedback") val hasTesterFeedback: Boolean,
    @SerialName("deleted_by_user") val deletedByUser: Boolean,
    /**
     * Which app this assessment was conducted in.
     *
     * The session's own rather than the account's: an assessment is the research record,
     * and a record that has to join to a profile to say what it was is a worse record.
     */
    val audience: String,
    /**
     * The versionCode of the app that started this assessment (V24).
     *
     * Null for an assessment made by v0.3.0 or older, which did not send its version:
     * "not known", never "version 0". Defaulted so the field's arrival changes no caller.
     */
    @SerialName("app_version_code") val appVersionCode: Int? = null,
    /**
     * Why the maker opened this assessment (`evaluate`, `reevaluate`, `diagnose`,
     * `work_in_progress`, `verify_fix`, `new_issue`, `customer_return`, `learn`, `other`),
     * decoded from the session's intake code. Only `evaluate` and `reevaluate` are full
     * assessments with a verdict; the rest are partial checks, which analysis keeps apart.
     *
     * Null for Kagua, and for a Fundi Bora code this server cannot read: "not known".
     */
    val purpose: String? = null,
    /** The language the maker chose for this assessment (`en`, `sw`), with [purpose]. */
    val language: String? = null,
    /**
     * The piece this assessment is of, so a re-assessment joins to the first one. Null for
     * Kagua, and for an assessment started before pieces existed or whose piece is gone.
     */
    @SerialName("piece_id") val pieceId: String? = null,
    /**
     * SHA-256 of the full system prompt the server assembled when the assessment started.
     * The prompt files change without an app release, so this is what says which version
     * of the protocol wrote the replies. Null where nothing recorded it.
     */
    @SerialName("prompt_sha") val promptSha: String? = null,
    /**
     * On what footing [userId] assessed the piece (V34), written when the assessment
     * started: `maker` for the piece's own maker, `manager` for the account that ran the
     * studio the piece was labelled for (a manager assessing a linked worker's piece, row
     * 11). Null for Kagua and for an assessment of no piece. A manager's wrong pick, a
     * different piece from the one the worker logged, is found among the `manager` rows.
     */
    @SerialName("assessed_as") val assessedAs: String? = null,
    /** The final assessment of the finished piece, made before a customer report (V34, row 27). */
    val final: Boolean = false,
    /**
     * Made on a shop's tablet by a walk-in customer (V39, row 12): copied from the account's
     * `shop_mode` when the assessment started.
     */
    @SerialName("shop_tablet") val shopTablet: Boolean = false,
    /**
     * How the tablet deleted its copy: `done` (the customer pressed "Done: delete this
     * assessment", or went back to the start screen), `left_app`, `screen_lock`, or `idle`
     * (five minutes with no touch). Null for an assessment not made on a tablet, and for one
     * whose tablet has not reported it (switched off mid-way, or not back online yet). The
     * server keeps the assessment whichever it is.
     */
    @SerialName("tablet_ended") val tabletEnded: String? = null,
    /** When the server heard [tabletEnded], epoch millis; null when it is null. */
    @SerialName("tablet_ended_at") val tabletEndedAt: Long? = null,
    /**
     * How many report links the shop tablet showed as a QR code for this assessment (V40, row
     * 31), used or not. Zero for every assessment not made on a tablet.
     */
    @SerialName("report_links") val reportLinks: Int = 0,
    /**
     * How many times a customer downloaded this assessment's PDF through those links, at most
     * three a link. A download does not move `updated_at`, so `updated_since` does not pick
     * up a new one; a full pull does.
     */
    @SerialName("report_downloads") val reportDownloads: Int = 0,
)

/**
 * One problem an assessment found, on the single-assessment route only: listing them for a
 * page of up to 200 assessments would mean reading every reply.
 *
 * Read from the stored replies on each request (`reports/DefectList.kt`), in the order the
 * reply gave them, worst first. The wording stays in the messages; these are the labels.
 */
@Serializable
data class ApiProblem(
    val title: String,
    /** structural, level, surface, material, upholstery, hardware, or other; null if not given. */
    val area: String?,
    /** serious, moderate, minor, or cosmetic; null if not given. */
    val severity: String?,
    /**
     * The skill it belongs to (frame_squareness, joint_fit, finishing, surface, material,
     * hardware). In replies written before the prompt wrote each problem once, a verdict
     * defect takes it from the diagnosis finding with the same title, and is null when no
     * finding has that title. Null for Kagua.
     */
    val dimension: String?,
    /**
     * The part of the piece the server puts it down to: frame, joinery, upholstery,
     * finishing, or assembly. Null when the labels do not say whose work it was (material,
     * structural or level with no dimension, other).
     */
    @SerialName("default_part") val defaultPart: String?,
)

@Serializable
data class ApiMessage(
    val role: String,
    val text: String,
    @SerialName("created_at") val createdAt: Long,
    /** SHA-256 hashes, in the order the customer took them. Fetch with /api/v1/photos. */
    val photos: List<String>,
    /**
     * Each photo's camera metadata (V25), in the same order as [photos]: the first entry
     * belongs to the first hash. Null for a photo sent without any, which is every photo
     * from v0.3.0 or older and every photo of a deleted account. Keys are
     * `PhotoMeta.FIELDS`; a key the camera did not fill is absent.
     *
     * A list beside [photos] rather than objects in its place, so a consumer reading the
     * hashes is unchanged. On this route only: the assessment list carries no messages.
     */
    @SerialName("photo_meta") val photoMeta: List<JsonObject?> = emptyList(),
)

@Serializable
data class ApiAssessmentDetail(
    val assessment: ApiAssessment,
    val messages: List<ApiMessage>,
    val feedback: ApiTesterFeedback?,
    /**
     * The assessment's problems, for every purpose. Empty when it found none or wrote no
     * verdict or diagnosis; null when they cannot be known, because the newest diagnosis
     * block would not decode (the stored defect count is null then too). Filled in by the
     * route from [messages], not by the store.
     */
    val problems: List<ApiProblem>? = null,
    /**
     * Who worked on it, as the manager answered "Who worked on this?" (V23). Empty for
     * Kagua and for an assessment where nobody was named, which reads as "not said"
     * rather than "nobody". Joins to `/api/v1/workers` on `worker_id`.
     */
    val workers: List<ApiSessionWorker> = emptyList(),
    /**
     * The tools to hand when the assessment started (V35, release scope row 10), as the
     * server worked them out: the maker's own, and on a piece labelled for a studio, the
     * maker's whole list and the studio manager's. Empty for Kagua, for an assessment of no
     * piece, and for one made before v0.6.0. Never shown to the fundi or sent to Claude.
     */
    val tools: List<ApiSessionTool> = emptyList(),
    /**
     * Each QR code the shop tablet showed for this assessment (V40, release scope row 31),
     * oldest first: when it was made, when it stopped working, and each download through it.
     * Empty for every assessment not made on a tablet. Only here; the list carries the counts.
     */
    @SerialName("report_link_times") val reportLinkTimes: List<ApiReportLinkTimes> = emptyList(),
)

/**
 * One `shop_report_links` row's times (V40), epoch millis. The token and its hash stay on the
 * server: the hash identifies a link nobody outside needs to name.
 */
@Serializable
data class ApiReportLinkTimes(
    @SerialName("created_at") val createdAt: Long,
    /** Thirty minutes after [createdAt]; a link used up sooner stopped at its third download. */
    @SerialName("expires_at") val expiresAt: Long,
    /** Each download, oldest first; at most three. */
    @SerialName("downloaded_at") val downloadedAt: List<Long>,
)

/** One `session_tools` row: a tool kind, whose list it came from (`maker`, `studio`), and its owner. */
@Serializable
data class ApiSessionTool(
    val kind: String,
    val source: String,
    /** `worker`, `manager`, `studio` or `rental`. */
    val owner: String,
)

/**
 * One bench photo at setup (V35, release scope row 5): who took it, when, where when the
 * fundi allowed location, and the tool list Claude drafted from it, before the fundi
 * confirmed or rejected each tool. The confirmed list is the account's tools.
 */
@Serializable
data class ApiBenchPhoto(
    val id: String,
    @SerialName("user_id") val userId: String,
    /** Fetch the bytes with /api/v1/photos. */
    val sha256: String,
    val latitude: Double?,
    val longitude: Double?,
    @SerialName("location_accuracy_m") val locationAccuracyM: Double?,
    /** The server's receipt time. */
    @SerialName("taken_at") val takenAt: Long,
    /** `{"tools":[{"kind":..., "seen":...}]}`, or null when the call failed. */
    val draft: JsonObject?,
    @SerialName("prompt_sha") val promptSha: String?,
    val model: String?,
)

/**
 * One `session_workers` row. A null [workerId] is the manager, who has no roster entry; a
 * null [part] names the worker on the whole piece.
 */
@Serializable
data class ApiSessionWorker(
    @SerialName("worker_id") val workerId: String?,
    /** frame, joinery, upholstery, finishing, assembly, or other; null for the whole piece. */
    val part: String?,
)

/**
 * One link between a worker's account and a studio's account (V31), from the append-only
 * record: made when both sides had listed each other, ended when either side archived its
 * entry or an account was deleted. A pair that linked again after ending is two rows.
 */
@Serializable
data class ApiWorkerLink(
    /** The worker's account, as `/api/v1/users` lists it. */
    @SerialName("worker_user_id") val workerUserId: String,
    /** The studio's account: the manager whose roster named the worker. */
    @SerialName("studio_user_id") val studioUserId: String,
    /** The roster entry the link was made on, as `/api/v1/workers` lists it. */
    @SerialName("worker_entry_id") val workerEntryId: String,
    /** `employee` or `temporary`, as the roster entry said when the link was made. */
    val employment: String,
    /** The server's clock when the link was first recorded. */
    @SerialName("linked_since") val linkedSince: Long,
    /** When it ended, or null while it holds. */
    @SerialName("ended_at") val endedAt: Long?,
)

/**
 * One roster entry (V23, V30), for the report that sets out each worker's work. The
 * manager is `user_id`; the worker has no account here, and [phone] is what links one
 * once both sides have listed each other (V31, `/api/v1/worker-links`). It links only to the
 * Fundi Bora account on that number, never to a Kagua account on the same number (V38).
 */
@Serializable
data class ApiWorker(
    val id: String,
    /** The manager's account, as `/api/v1/users` lists it. */
    @SerialName("user_id") val userId: String,
    /** Null once the manager's account is deleted, as the manager's own name is. */
    val name: String?,
    /** E.164, or null for an entry added without a number, and null after deletion. */
    val phone: String?,
    /** `employee` or `temporary`. Every entry from before V30 is an employee. */
    val employment: String,
    /** When the manager archived this entry, or null while it is on the roster. */
    @SerialName("archived_at") val archivedAt: Long?,
    @SerialName("created_at") val createdAt: Long,
    /** The server's receipt time of the last write, never the phone's clock (V18). */
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class ApiTesterFeedback(
    /** The merge key, in both directions. */
    @SerialName("session_id") val sessionId: String,
    val mistakes: String,
    @SerialName("mistakes_detail") val mistakesDetail: String?,
    @SerialName("advice_stars") val adviceStars: Int,
    @SerialName("item_quality") val itemQuality: Int,
    @SerialName("extra_feedback") val extraFeedback: String?,
)

/**
 * One piece (V14): what groups a maker's assessments. No label: what the maker calls a
 * piece can be a customer's name, and the PIs have not yet said whether it may leave the
 * server (plan v7 section 9). Assessments join on `piece_id`.
 */
@Serializable
data class ApiPiece(
    val id: String,
    /** The maker's account, as `/api/v1/users` lists it. */
    @SerialName("user_id") val userId: String,
    @SerialName("item_type_id") val itemTypeId: String,
    @SerialName("created_at") val createdAt: Long,
    /**
     * The studio the piece is for (V34, row 1): an entry of the maker's own list of studios
     * they work for (`worker_studios.id`), or null for "My own job" and for a piece never
     * asked. The entry's number is what links it to the studio's account
     * (`/api/v1/worker-links`).
     */
    @SerialName("studio_entry_id") val studioEntryId: String? = null,
    /**
     * When the maker answered "Which studio is this for?": at creation, or later for a piece
     * made before v0.6.0. Null for a piece never asked, which is not "My own job".
     */
    @SerialName("studio_chosen_at") val studioChosenAt: Long? = null,
    /**
     * The maker's last answer to "Is this piece finished?" on the piece's page (V44, row 55):
     * `in_progress` or `finished`; null if never answered. Not what the phone shows: it shows
     * the newer of this and the stage the latest assessment's purpose implies.
     */
    val stage: String? = null,
    /** When [stage] was set, the server's clock; null with it. */
    @SerialName("stage_set_at") val stageSetAt: Long? = null,
)

/**
 * One answer to "Is this piece finished?" (V44, row 55), a repeat included. Append-only.
 */
@Serializable
data class ApiPieceStageChange(
    val id: Long,
    @SerialName("piece_id") val pieceId: String,
    /** The maker, who answered. */
    @SerialName("user_id") val userId: String,
    /** Null for the first answer. */
    @SerialName("old_stage") val oldStage: String?,
    /** `in_progress` or `finished`. */
    @SerialName("new_stage") val newStage: String,
    /** The server's clock. */
    val at: Long,
)

/**
 * One change of a piece's studio label after the piece was made (V34, row 2): the first
 * answer for a piece never asked (`first_choice`), or its one `correction`. Append-only.
 */
@Serializable
data class ApiPieceStudioChange(
    val id: Long,
    @SerialName("piece_id") val pieceId: String,
    /** The maker, who made the change. */
    @SerialName("user_id") val userId: String,
    /** `first_choice` or `correction`. */
    val kind: String,
    /** Null for none: a first choice, or "My own job". */
    @SerialName("old_studio_entry_id") val oldStudioEntryId: String?,
    @SerialName("new_studio_entry_id") val newStudioEntryId: String?,
    /** The server's clock. */
    val at: Long,
)

/** One answer to "Which studio are you at today?" (V34, row 9): one per account and Nairobi day. */
@Serializable
data class ApiStudioDay(
    @SerialName("user_id") val userId: String,
    /** Nairobi date, "2026-11-16". */
    val day: String,
    /** An entry of the account's own list of studios, or null for its own workshop. */
    @SerialName("studio_entry_id") val studioEntryId: String?,
    @SerialName("answered_at") val answeredAt: Long,
)

/**
 * One Fundi Bora detail answer (V37, row 38): the answer to one detail button of one
 * improvement in a diagnosis, prefetched when the diagnosis arrived or asked for on a tap.
 * [openedAt] is when the fundi first opened it, null for one never opened; only an opened
 * answer is also in the assessment's messages, as [openedMessageId]. [findingTitle] and
 * [answerText] are null once the account is deleted.
 */
@Serializable
data class ApiDetailAnswer(
    val id: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("source_message_id") val sourceMessageId: String?,
    @SerialName("finding_index") val findingIndex: Int?,
    @SerialName("finding_title") val findingTitle: String?,
    /** "what_we_found", "cause", "next_time" or "tool". */
    @SerialName("detail_kind") val detailKind: String,
    /** "prefetch" or "tap". */
    val source: String,
    @SerialName("answer_text") val answerText: String?,
    val model: String?,
    /** The thinking effort asked for, or null for the API's default (high). */
    val effort: String?,
    @SerialName("prompt_sha") val promptSha: String?,
    @SerialName("usage_event_id") val usageEventId: Long?,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("opened_at") val openedAt: Long?,
    @SerialName("opened_message_id") val openedMessageId: String?,
)

/**
 * One translation of a Fundi Bora reply (V41, row 29), written when the fundi first switched the
 * assessment to the other language. [sourceSha256] is the SHA-256 of the original reply's text,
 * and [messageId] the first stored reply with that text. [translatedText] is null once the
 * account is deleted. A row records the first switch only, not each later one.
 */
@Serializable
data class ApiTranslation(
    val id: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("message_id") val messageId: String?,
    @SerialName("source_sha256") val sourceSha256: String,
    /** "en" or "sw": the language translated into. */
    val language: String,
    @SerialName("translated_text") val translatedText: String?,
    val model: String?,
    /** SHA-256 of the translation prompt that wrote it. */
    @SerialName("prompt_sha") val promptSha: String?,
    @SerialName("usage_event_id") val usageEventId: Long?,
    @SerialName("created_at") val createdAt: Long,
)

/**
 * A tester's answer to "Was this review helpful?" after a Fundi Bora verdict (V36, row 7):
 * one per assessment, the first answer sent. [userId] is null once the tester's account is
 * deleted; the answer stays.
 */
@Serializable
data class ApiReviewHelpful(
    @SerialName("session_id") val sessionId: String,
    @SerialName("user_id") val userId: String?,
    val helpful: Boolean,
    @SerialName("answered_at") val answeredAt: Long,
)

/**
 * One PDF report the server issued (V32): which piece or worker, which kind, which
 * assessments and problems it printed, and the hash of the file that left the server.
 *
 * `defect_snapshot` is what was printed, kept for when the replies are purged or the parser
 * changes: each assessment's level and headline, each problem's labels and the part it was
 * printed under, and each worker row's part and `worker_id`. The names the report printed
 * stay in the database row and are not carried here, as the roster's names are not: join
 * `worker_id` to `/api/v1/workers`.
 */
@Serializable
data class ApiReport(
    val id: String,
    /** The piece, or null for a `worker_work` report, which spans pieces. */
    @SerialName("piece_id") val pieceId: String?,
    /** The account that issued it. */
    @SerialName("user_id") val userId: String,
    /** customer, part_issues, part_fixes, full, to_manager, or worker_work. */
    val kind: String,
    /** Every assessment the report covered. */
    @SerialName("session_ids") val sessionIds: List<String>,
    /** The parts a part report covered; null for every other kind. */
    val parts: List<String>?,
    /** The roster worker a `worker_work` report is about; null for every other kind. */
    @SerialName("worker_id") val workerId: String?,
    /** Every problem printed, as `<message_id>:<ordinal>` in the reply the list was read from. */
    @SerialName("defect_refs") val defectRefs: List<String>,
    @SerialName("defect_snapshot") val defectSnapshot: JsonObject,
    val sha256: String,
    @SerialName("byte_size") val byteSize: Int,
    @SerialName("issued_at") val issuedAt: Long,
)

/**
 * One PesaLog transaction (V33). `counterparty_code` is the same HMAC as in Fundi Bora's
 * M-Pesa records, so it joins across the two apps and across accounts; the number or name it
 * came from was never stored. Join `user_id` to `/api/v1/users`: a PesaLog account is a
 * Fundi Bora account.
 */
@Serializable
data class ApiTrackerTransaction(
    val id: Long,
    @SerialName("user_id") val userId: String,
    /** `mpesa` or `airtel`. */
    val network: String,
    /** The transaction code the message printed; unique per account and network. */
    val code: String,
    /** `in`, `out`, or `other` for money that stayed the person's own. */
    val direction: String,
    val type: String,
    @SerialName("amount_kes") val amountKes: Double,
    @SerialName("fee_kes") val feeKes: Double?,
    @SerialName("balance_after_kes") val balanceAfterKes: Double?,
    /** When the phone received the message, on the phone's clock. */
    @SerialName("occurred_at") val occurredAt: Long,
    @SerialName("counterparty_code") val counterpartyCode: String?,
    /** `phone` or `name`: what the code was computed from. */
    @SerialName("counterparty_basis") val counterpartyBasis: String?,
    /**
     * V42: the HMAC of the other person's normalised name, under the same key; null when the
     * row named nobody, or came before V42 or from a phone that did not send the name.
     */
    @SerialName("counterparty_name_code") val counterpartyNameCode: String?,
    /**
     * V42: the HMAC of the number cut to what money received shows ("0720***123"); null when
     * the row had no number, or came before V42 or from PesaLog 0.1.0 on money received. Same
     * person: equal `counterparty_code` with basis `phone`, or equal name code and equal
     * masked-number code (docs/data-api.md, "PesaLog").
     */
    @SerialName("counterparty_masked_code") val counterpartyMaskedCode: String?,
    @SerialName("parser_version") val parserVersion: Int,
    @SerialName("app_version") val appVersion: Int,
    /** The server's clock, at the first upload. */
    @SerialName("received_at") val receivedAt: Long,
    val category: String?,
    /** Free text the person typed; can name people. */
    val comment: String?,
    @SerialName("annotated_at") val annotatedAt: Long?,
)

/** How many mobile money messages PesaLog could not read, for one account, network and day. */
@Serializable
data class ApiTrackerUnreadCount(
    @SerialName("user_id") val userId: String,
    val network: String,
    /** Nairobi date, "2026-11-12". */
    val day: String,
    val unread: Int,
    @SerialName("parser_version") val parserVersion: Int,
    @SerialName("app_version") val appVersion: Int,
    @SerialName("updated_at") val updatedAt: Long,
)

/** One deletion a person asked for from PesaLog's Settings, and how many rows it removed. */
@Serializable
data class ApiTrackerDeletion(
    val id: Long,
    @SerialName("user_id") val userId: String,
    @SerialName("deleted_at") val deletedAt: Long,
    @SerialName("transactions_deleted") val transactionsDeleted: Int,
    @SerialName("unread_days_deleted") val unreadDaysDeleted: Int,
    @SerialName("app_version") val appVersion: Int?,
)

/**
 * One deleted account, for the record of deletions kept off the server (row 93): what a restore
 * from a backup must repeat. Its id, its app and when it was deleted; never a number or a name,
 * which the account no longer has and the record must not keep.
 */
@Serializable
data class ApiAccountDeletion(
    @SerialName("account_id") val accountId: String,
    /**
     * `kagua` or `fundi_bora`, as the portal's delete-account audit line names it. A Fundi Bora
     * account's Kagua shop account (V43) is `kagua`; deleting its Fundi Bora account deletes it too.
     */
    val app: String,
    @SerialName("deleted_at") val deletedAt: Long,
)

/**
 * One report of a problem with a reply Claude wrote (V48, row 102). No name and no number: join
 * `account_id` to `/users` for those. `note` is free text a person typed and may itself name
 * somebody or hold other personal details, so this route returns personal data; research use of
 * it needs IRB clearance. `account_id` is null once the account's row is gone; an anonymised
 * account keeps its id and loses the note.
 */
@Serializable
data class ApiAiReport(
    @SerialName("report_id") val reportId: String,
    /** When the server received it, epoch millis. */
    @SerialName("created_at") val createdAt: Long,
    /** `kagua` or `fundi_bora`, as [deletionApp] names an app. */
    val app: String,
    @SerialName("account_id") val accountId: String?,
    @SerialName("session_id") val sessionId: String,
    /** The server's id of the reply reported, a row of the assessment's messages. */
    @SerialName("message_id") val messageId: String,
    /** `offensive`, `wrong` or `other`. */
    val reason: String,
    /** The language the reply was shown in: `en` or `sw`. */
    @SerialName("shown_language") val shownLanguage: String,
    val note: String?,
)

/**
 * An account's app as the record of deletions names it (row 93), and as the portal's
 * delete-account audit line does (row 73): `kagua` or `fundi_bora`. One mapping, so the record,
 * the data API and the audit trail cannot name one app two ways.
 */
fun deletionApp(audience: Audience): String = when (audience) {
    Audience.BUYER -> "kagua"
    Audience.FUNDI -> "fundi_bora"
}

/** [deletionApp] for an audience id read from the database; an id no build knows is kept as it is. */
internal fun deletionApp(audienceId: String): String =
    Audience.fromId(audienceId)?.let(::deletionApp) ?: audienceId

@Serializable
data class ApiError(val error: String, val detail: String? = null)
