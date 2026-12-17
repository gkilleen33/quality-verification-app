package com.qualityverifier.di

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.room.Room
import com.qualityverifier.data.auth.AuthClient
import com.qualityverifier.data.auth.DeletedAccountClear
import com.qualityverifier.data.auth.EncryptedPrefsTokenStore
import com.qualityverifier.data.auth.HeldTokenStore
import com.qualityverifier.data.auth.LocalAccountGuard
import com.qualityverifier.data.auth.PrefsLocalAccountOwner
import com.qualityverifier.data.auth.TokenProvider
import com.qualityverifier.data.auth.TokenStore
import com.qualityverifier.data.chat.ChatService
import com.qualityverifier.data.chat.ServerChatService
import com.qualityverifier.data.db.AppDatabase
import com.qualityverifier.data.db.ImageFileStore
import com.qualityverifier.data.fundi.BenchApi
import com.qualityverifier.data.fundi.BenchClient
import com.qualityverifier.data.fundi.FundiProfileClient
import com.qualityverifier.data.fundi.FundiProfiles
import com.qualityverifier.data.fundi.TranslationApi
import com.qualityverifier.data.fundi.TranslationClient
import com.qualityverifier.data.location.LocationCapture
import com.qualityverifier.data.location.LocationPreference
import com.qualityverifier.data.reports.ReportApi
import com.qualityverifier.data.reports.ReportClient
import com.qualityverifier.data.session.FileRunProgressStore
import com.qualityverifier.data.session.ReviewAnswers
import com.qualityverifier.data.aireports.AiReplyReports
import com.qualityverifier.data.aireports.AiReportClient
import com.qualityverifier.data.session.RoomSessionRepository
import com.qualityverifier.data.session.RunProgressStore
import com.qualityverifier.data.session.SessionRepository
import com.qualityverifier.data.shop.PrefsTabletEndQueue
import com.qualityverifier.data.shop.ShopTabletFlag
import com.qualityverifier.data.shop.ShopTabletWipe
import com.qualityverifier.data.sync.AccountActions
import com.qualityverifier.data.sync.AssessmentSync
import com.qualityverifier.data.sync.PieceApi
import com.qualityverifier.data.sync.ShopReportLinkApi
import com.qualityverifier.data.sync.SyncClient
import com.qualityverifier.data.terms.TermsApi
import com.qualityverifier.data.terms.TermsClient
import com.qualityverifier.data.terms.TermsRequiredInterceptor
import com.qualityverifier.data.terms.TermsSignal
import com.qualityverifier.data.update.AppIdentityInterceptor
import com.qualityverifier.data.update.AppVersionCheck
import com.qualityverifier.data.workers.RoomStudioRepository
import com.qualityverifier.data.workers.RoomWorkerRepository
import com.qualityverifier.data.workers.StudioDays
import com.qualityverifier.data.workers.StudioRepository
import com.qualityverifier.data.workers.WorkerRepository
import com.qualityverifier.domain.AppId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Hand-rolled dependency container. Deliberately not Hilt: the whole point of the
 * Phase 1 / Phase 2 split was that migrating the app meant editing this one file.
 *
 * **Phase 2, done.** What changed here and nowhere else:
 *  - [ChatService] is now [ServerChatService], posting one turn to our own server
 *    instead of the whole conversation to `api.anthropic.com`
 *  - the API key store is gone entirely, replaced by [TokenStore]
 *  - the prompt repository is gone: the server assembles the system prompt, so the phone
 *    no longer fetches protocols and cannot substitute one
 *
 * No ViewModel or screen changed for any of that, which was the claim being tested.
 *
 * **Shared by both apps**, which is why it lives in `:core`. It holds what Kagua and Fundi
 * Bora both need and nothing either one has to itself; an app that needs more composes
 * this rather than reimplementing it. The lookup that reaches it — `ui.appContainer` —
 * stays with each app, because it reads that app's own Application subclass.
 */
class AppContainer(
    context: Context,
    /**
     * Where the server is.
     *
     * A parameter rather than `BuildConfig.SERVER_BASE_URL`, which was the only thing in
     * this whole layer that knew which app it was compiled into. Each app still compiles
     * its own value in and passes it here, so the deployment story is unchanged: changing
     * the backend still means a release.
     */
    private val baseUrl: String,
    /**
     * Which assessment endpoint this app posts to.
     *
     * The second thing in this layer that differs between the apps, and for the same
     * reason as the first: the endpoint chooses the system prompt, so it is part of what
     * an app *is*. Defaulted to Kagua's, which is the safe direction to be wrong in — a
     * caller that forgets gets the buying prompt, and the server refuses it outright if
     * the account is a fundi's rather than quietly coaching a buyer.
     */
    private val chatPath: String = "v1/chat",
    /**
     * Which app this is, sent as X-App-Id. No default, unlike [chatPath]: both apps share
     * a versionCode, so a wrong id here would apply the other app's minimum to this one.
     */
    appId: AppId,
    /** The app's own BuildConfig.VERSION_CODE, sent as X-App-Version. */
    versionCode: Int,
    /** False in debug builds, which send the headers but skip the update prompt. */
    checkForUpdates: Boolean,
    /**
     * Whether the location switch counts only once the person has answered the question
     * (see [LocationPreference]). True in Fundi Bora, whose switch defaulted to on before
     * makers were asked. Defaulted to false, Kagua's, so Kagua is unchanged.
     */
    locationAnswerRequired: Boolean = false,
) {

    private val appContext = context.applicationContext

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        // Every request says which app and which build it comes from. The server records
        // the build on each new assessment and refuses one below the minimum with 426;
        // on a 426 the config is read again so the blocking screen appears at once.
        .addInterceptor(AppIdentityInterceptor(appId, versionCode) { appVersionCheck.check() })
        // A 403 terms_required, from any route, records the answer and tells Fundi Bora's
        // navigation to open the terms screen. Kagua's server sends none while Kagua has no
        // terms, so this never fires there.
        .addInterceptor(
            TermsRequiredInterceptor {
                tokenStore.setTermsRequired(true)
                termsSignal.raise()
            },
        )
        .connectTimeout(30, TimeUnit.SECONDS)
        // Our server waits on Claude, so a turn can still take minutes. The nginx read
        // timeout in front of it is 180s; this has to outlast that or the phone gives up
        // on an answer that is on its way.
        .readTimeout(200, TimeUnit.SECONDS)
        .writeTimeout(200, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val database: AppDatabase = Room.databaseBuilder(
        appContext,
        AppDatabase::class.java,
        "quality_verifier.db",
    ).addMigrations(*AppDatabase.MIGRATIONS).build()

    /**
     * Whether assessments record where they were made. Chosen at sign-up, set in Settings.
     * Declared before [images], which reads it, and [localAccount], whose clear forgets it.
     */
    val locationPreference = LocationPreference(appContext, locationAnswerRequired)

    /**
     * Photos, and the camera metadata kept beside them. The location switch also decides
     * whether a photo's own GPS is kept: off means the camera's point is never sent either.
     */
    val images: ImageFileStore = ImageFileStore(appContext, mayRecordLocation = { locationPreference.records })

    /** A Kagua plan's photos and answers while they are collected, beside the photos (row 57). */
    val runProgress: RunProgressStore = FileRunProgressStore(images::sessionDir)

    /**
     * Whether the handset is a shop's tablet (row 12). Its own file, which signing out and a
     * refused refresh token leave alone; only the next sign-in changes it.
     */
    private val shopTabletFlag = ShopTabletFlag(appContext)

    val tokenStore: TokenStore = EncryptedPrefsTokenStore(appContext, shopTabletFlag)

    init {
        // Fundi Bora's M-Pesa answers on this phone (v0.5.0 to v0.7.0): when the fundi agreed
        // to reading and sending, and any withdrawal not yet sent. The reading was deleted in
        // v0.7.1 (row 17), so the answers apply to nothing; the file goes. Every sync since
        // v0.6.0 sent pending withdrawals, and the server keeps the consent records (V28).
        // A no-op once the file is gone, and in Kagua, which never had one.
        appContext.deleteSharedPreferences(RETIRED_MPESA_PREFS)
    }

    /**
     * Clears the local data when a different account signs in (see [LocalAccountGuard]).
     *
     * Every Room table and every photo: assessments, messages, pieces, the roster and all
     * the pending queues belong to the account that made them. In Fundi Bora the answer to
     * the location question does too, so it is forgotten and the new maker is asked on the
     * home screen; otherwise every assessment they made would record the previous maker's
     * yes. Kagua's location preference stays, as before (see [LocationPreference]).
     */
    private val localAccount = LocalAccountGuard(
        owner = PrefsLocalAccountOwner(appContext),
        clearLocalData = {
            database.clearAllTables()
            images.deleteAll()
            if (locationAnswerRequired) locationPreference.forget()
        },
    ).also {
        // An install from v0.3.0 still signed in: its tokens name the owner, so record it
        // now, before anybody can sign out and somebody else sign in.
        it.adoptIfUnrecorded(tokenStore::userId)
    }

    /**
     * One fix per assessment, taken without the customer doing anything.
     *
     * Held here rather than created per screen so the preference and the capture cannot
     * disagree about whether recording is on.
     */
    val locationCapture = LocationCapture(appContext, locationPreference)

    /**
     * Whether this build is behind the release, or below the minimum the server serves.
     * Checked when the app starts (each app's Application calls [AppVersionCheck.check])
     * and after each sign-in (below). The home screen shows the banner; each app's nav
     * shows the blocking screen.
     */
    val appVersionCheck: AppVersionCheck = AppVersionCheck(
        client = httpClient,
        baseUrl = baseUrl,
        json = json,
        appId = appId,
        versionCode = versionCode,
        enabled = checkForUpdates,
    )

    val authClient: AuthClient = AuthClient(
        client = httpClient,
        store = tokenStore,
        baseUrl = baseUrl,
        json = json,
        // For the refresh_tokens row, so a lost handset can be identified when its
        // token is revoked. Model only; nothing that identifies a person.
        deviceName = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})",
        onSignedIn = { appVersionCheck.check() },
        // A sign-in has a first download to wait for, and Home says so until it ends (row 81).
        afterEntering = { bySignIn -> assessmentSync.entered(bySignIn) },
        beforeSaving = { userId ->
            // A push from a sign-out moments ago may still be reading the queues. The clear
            // below would delete what it has not sent yet, so it finishes first. Bounded:
            // the push starts no request after SIGN_OUT_PUSH_MILLIS, and each request it
            // makes gives up after PUSH_CALL_SECONDS.
            signOutPush?.join()
            if (localAccount.beforeSigningIn(userId)) {
                Log.i(TAG, "A different account signed in; cleared the previous one's local data")
            }
        },
    )

    private val tokenProvider = TokenProvider(
        store = tokenStore,
        refresher = authClient::refresh,
    )

    val sessionRepository: SessionRepository = RoomSessionRepository(
        dao = database.sessionDao(),
        images = images,
    )

    private val syncClient = SyncClient(
        client = httpClient,
        tokens = tokenProvider,
        baseUrl = baseUrl,
        json = json,
    )

    val chatService: ChatService = ServerChatService(
        client = httpClient,
        tokens = tokenProvider,
        images = images,
        sessionStart = sessionRepository::startOf,
        baseUrl = baseUrl,
        json = json,
        chatPath = chatPath,
    )

    /** The manager's roster. Fundi Bora's; Kagua links it and never writes to it. */
    val workerRepository: WorkerRepository = RoomWorkerRepository(database.sessionDao())

    /** The studios this account works at (V31). Fundi Bora's, as the roster is. */
    val studioRepository: StudioRepository = RoomStudioRepository(database.sessionDao())

    // The endpoint is what an app *is* (see chatPath), so it also says whether the app has
    // a roster.
    private val rosterEnabled = chatPath.startsWith("v1/fundi")

    /**
     * "Which studio are you at today?" (V34). Fundi Bora's, as the studio list is; Kagua
     * links it and never asks.
     */
    val studioDays: StudioDays = StudioDays(database.sessionDao(), syncClient)

    /** A tester's "Was this review helpful?" after a Fundi Bora verdict (V36). */
    val reviewAnswers: ReviewAnswers = ReviewAnswers(database.sessionDao(), syncClient)

    /**
     * "Report a problem" under a reply Claude wrote, in both apps (V48, row 102). Its own call
     * limit, unlike [httpClient]'s minutes for Claude: the sheet waits on the send, and a stalled
     * one is better kept for the next sync after [REPORT_SEND_SECONDS] than watched for minutes.
     */
    val aiReplyReports: AiReplyReports = AiReplyReports(
        database.aiReportDao(),
        AiReportClient(
            httpClient.newBuilder().callTimeout(REPORT_SEND_SECONDS, TimeUnit.SECONDS).build(),
            tokenProvider, baseUrl, json,
        ),
    )

    val assessmentSync: AssessmentSync = AssessmentSync(
        client = syncClient,
        sessions = sessionRepository,
        images = images,
        tokens = tokenStore,
        workers = workerRepository,
        studios = studioRepository,
        rosterEnabled = rosterEnabled,
        studioDays = studioDays.takeIf { rosterEnabled },
        reviewAnswers = reviewAnswers.takeIf { rosterEnabled },
        aiReports = aiReplyReports,
    )

    /** True when this account is one of our evaluators. Read from the cached profile. */
    val isTester: Boolean get() = tokenStore.isTester()

    /**
     * True when this handset is a shop's tablet (server V39, row 12): the tablet keeps no
     * customer's assessment. From the last sign-in answer and profile, and still true after a
     * sign-out or a refused refresh token, until another account signs in (see
     * [ShopTabletFlag]). Fundi Bora accounts are never shops (a CHECK on the server), so this
     * is false there.
     */
    val shopMode: Boolean get() = shopTabletFlag.isShopTablet

    /**
     * Deletes the shop tablet's copy of every assessment and reports how (row 12). Every Room
     * table and every photo file, as a different account signing in does: one customer's
     * assessment is all a tablet ever holds. Kagua's shop mode calls it; nothing else does.
     */
    val shopTablet: ShopTabletWipe = ShopTabletWipe(
        localSessionIds = { sessionRepository.knownSessions().keys },
        clearLocal = {
            withContext(Dispatchers.IO) {
                // A report of an AI reply the customer made and the tablet has not sent yet
                // (row 102) outlives the wipe, so the next sync sends it; the server keeps the
                // ended assessment, so it is still taken. Everything else goes, as before.
                val waiting = database.aiReportDao().unsent()
                database.clearAllTables()
                waiting.forEach { database.aiReportDao().insert(it) }
                images.deleteAll()
            }
        },
        pending = PrefsTabletEndQueue(appContext),
        api = syncClient,
    )

    /**
     * The customer's PDF by QR code on a shop's tablet (server V40, row 31): the link the code
     * holds. Kagua's shop mode asks for it; nothing else does.
     */
    val shopReportLinks: ShopReportLinkApi = syncClient

    /** A Fundi Bora piece's stage and its sent reports (rows 55 and 56). Kagua links it and never calls it. */
    val pieces: PieceApi = syncClient

    /** This account's own number, E.164, from the cached profile; null until a v0.7.0 server answers. */
    val ownPhone: String? get() = tokenStore.ownPhone()

    val account: AccountActions = AccountActions(syncClient)

    /** Raised on any 403 terms_required. Fundi Bora's navigation listens; Kagua does not. */
    val termsSignal = TermsSignal()

    /**
     * The terms routes. Only Fundi Bora's terms screen and Settings call them; Kagua links
     * this and never calls it. Through the shared client and token provider, as
     * [fundiProfiles] is.
     */
    val terms: TermsApi = TermsClient(
        client = httpClient,
        tokens = tokenProvider,
        store = tokenStore,
        baseUrl = baseUrl,
        json = json,
    )

    /**
     * The maker's setup answers. Only Fundi Bora constructs a screen that touches it;
     * Kagua links it and never calls it.
     *
     * Held here rather than built by that app so it goes through the same http client and
     * the same single-flight token provider as everything else. An app that assembled its
     * own would be one 401 away from spending a rotated refresh token twice.
     */
    val fundiProfiles: FundiProfiles = FundiProfileClient(
        client = httpClient,
        tokens = tokenProvider,
        baseUrl = baseUrl,
        json = json,
    )

    /** The bench photo at setup (V35). Fundi Bora's; Kagua links it and never calls it. */
    val bench: BenchApi = BenchClient(
        client = httpClient,
        tokens = tokenProvider,
        images = images,
        baseUrl = baseUrl,
        json = json,
    )

    /**
     * Fundi Bora's English and Kiswahili switch (v0.7.0, row 29). Kagua links it and never
     * calls it. On the shared client: its 200-second read timeout outlasts the server's
     * 150-second wait for a first translation.
     */
    val translations: TranslationApi = TranslationClient(
        client = httpClient,
        tokens = tokenProvider,
        baseUrl = baseUrl,
        json = json,
    )

    /**
     * Fundi Bora's PDF reports (plan v7 §5.4). Kagua links it and never calls it.
     *
     * On its own copy of the client with a 150-second call timeout: a call timeout bounds
     * the whole call, where the shared client's 200-second read timeout restarts with every
     * byte and never fires on a link that trickles. 150 is the server's 35 at most (the
     * render wait and the render) plus about 102 for 500 KB at 40 kbps plus a margin, and
     * under nginx's 180, so the phone ends a stalled request and shows its own message.
     */
    val reports: ReportApi = ReportClient(
        client = httpClient.newBuilder().callTimeout(REPORT_CALL_SECONDS, TimeUnit.SECONDS).build(),
        tokens = tokenProvider,
        baseUrl = baseUrl,
        json = json,
    )

    /**
     * Signs out locally. The refresh token stays revocable server-side regardless.
     *
     * Clears the tokens at once. The local data stays for the same account signing back
     * in, and is cleared at the next sign-in if that is somebody else (see [localAccount]).
     * That clear takes the queues the server has not received: pending deletes, evaluator
     * reviews, piece names, roster writes and session worker sets. So unless
     * [pushPendingWork] is false, the account's queues are pushed first, best effort, with
     * a copy of the tokens just cleared.
     *
     * The push runs in [background], not in the screen's scope: the caller navigates to
     * sign-in straight away, which would cancel a screen-scoped push before it sent
     * anything, and a busy spinner on Profile and Settings would keep somebody waiting on
     * a slow connection for work they cannot see. It uses the copy rather than the stored
     * tokens so that everything it sends goes as the account that made it, even if somebody
     * else signs in meanwhile; that sign-in waits for it (see `beforeSaving`).
     *
     * @param pushPendingWork false after the account has been deleted. The server has
     *   already revoked its refresh tokens, and its owner has just closed it: sending it
     *   new names, roster entries and reviews afterwards is not what they asked for.
     */
    fun signOut(pushPendingWork: Boolean = true) {
        val held = tokenProvider.signOutKeepingCopy() ?: return
        if (!pushPendingWork) return
        signOutPush = background.launch {
            val pushed = try {
                withTimeoutOrNull(SIGN_OUT_PUSH_MILLIS) { pushingAs(held).push() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never allowed to crash the app over work that stays on the phone anyway.
                Log.w(TAG, "Push at sign-out failed", e)
                return@launch
            }
            if (pushed == null) Log.i(TAG, "Push at sign-out ran out of time; the rest stays on the phone")
            else Log.i(TAG, "Pushed before sign-out: $pushed")
        }
    }

    /** Outlives every screen, so navigating away from sign-out does not cancel its push. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Deletes a Kagua report from the phone, and from the server when [alsoFromServer], as My
     * reports' delete does (v0.7.1, row 57: delete is on the report's page now). Run here so
     * leaving the page, which goes with the report, does not cancel it.
     */
    fun deleteReport(sessionId: String, alsoFromServer: Boolean) {
        background.launch {
            if (alsoFromServer) sessionRepository.recordPendingRemoteDelete(sessionId) else sessionRepository.dismissLocally(sessionId)
            sessionRepository.deleteSession(sessionId)
            runCatching { assessmentSync.run() }
        }
    }

    /** The latest push at sign-out, which the next sign-in waits for. */
    @Volatile private var signOutPush: Job? = null

    /**
     * What this phone does when its account is deleted (v0.7.2, row 76): it runs
     * [localAccount]'s clear, the one a different account signing in runs, so the two always
     * clear the same things. Declared down here because it needs [background].
     *
     * A clear the last run owed and did not finish is finished now, before any screen exists:
     * the tokens go on this thread, so the app opens signed out, and the clear follows in
     * [background].
     */
    private val deletedAccount = DeletedAccountClear(
        guard = localAccount,
        deleteAccount = account::deleteAccount,
        whileSyncStopped = { block ->
            // Nothing in flight is worth its answer once the account is gone, and a sync
            // waiting on a photo would hold the clear until it arrived.
            assessmentSync.stoppedWhile(whileWaiting = { httpClient.dispatcher.cancelAll() }, block = block)
        },
        removeTokens = { tokenProvider.signOut() },
        scope = background,
    ).also { it.finishOwed() }

    /**
     * "Delete my account" for both settings screens: `DELETE /v1/account`, and on success
     * the note that this phone's copy is owed a clear. False when the server did not confirm,
     * and then nothing on the phone changes.
     */
    suspend fun deleteAccount(): Boolean = deletedAccount.deleteOnServer()

    /**
     * Clears the phone after the server has deleted its account (row 76): every Room table
     * and every photo, then [alsoClear], then the tokens, then whose the phone was. Suspends
     * until all of it is done, on [background]'s threads, so the caller may be on the main
     * thread. Each app's navigation calls it before it leaves for the first screen; [signOut]
     * after it finds nothing left to do.
     *
     * @param alsoClear what the app keeps outside this container (Fundi Bora's report PDFs).
     *   Blocking, and run on [background]'s threads.
     */
    suspend fun clearAfterAccountDeleted(alsoClear: () -> Unit = {}) = deletedAccount.clearPhone(alsoClear)

    /**
     * True once, in a process that began by finishing a deleted account's clear: the app is
     * signed out, and the screens Android restored were that account's. Each app's navigation
     * asks when it is first drawn, and opens on its first screen instead.
     */
    fun takeDeletedAccountAtStart(): Boolean = deletedAccount.takeLeftAtStart()

    /**
     * Its own calls time out, unlike [httpClient]'s, which wait minutes for Claude.
     * Coroutine cancellation cannot interrupt a blocking OkHttp call, so without this one
     * slow request would hold the push, and a sign-in waiting on it, past its time limit.
     * Built from [httpClient] so it keeps the app identity headers and the connection pool.
     */
    private val pushHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder().callTimeout(PUSH_CALL_SECONDS, TimeUnit.SECONDS).build()
    }

    /**
     * An [AssessmentSync] that sends as [held], over [pushHttpClient].
     *
     * Its own token provider, so a refresh during the push saves into the copy and never
     * into the stored tokens, which by then belong to nobody or to the next account. Its
     * own refresh client too, used only for [AuthClient.refresh], so the refresh is bound
     * by the same call timeout.
     */
    private fun pushingAs(held: HeldTokenStore): AssessmentSync {
        val refresher = AuthClient(
            client = pushHttpClient,
            store = held,
            baseUrl = baseUrl,
            json = json,
            deviceName = "",
        )
        val tokens = TokenProvider(store = held, refresher = refresher::refresh)
        val client = SyncClient(client = pushHttpClient, tokens = tokens, baseUrl = baseUrl, json = json)
        return AssessmentSync(
            client = client,
            sessions = sessionRepository,
            images = images,
            tokens = held,
            workers = workerRepository,
            studios = studioRepository,
            rosterEnabled = rosterEnabled,
            studioDays = StudioDays(database.sessionDao(), client).takeIf { rosterEnabled },
            reviewAnswers = ReviewAnswers(database.sessionDao(), client).takeIf { rosterEnabled },
            aiReports = AiReplyReports(database.aiReportDao(), AiReportClient(pushHttpClient, tokens, baseUrl, json)),
        )
    }

    val isSignedIn: Boolean get() = tokenStore.isSignedIn()

    private companion object {
        const val TAG = "AppContainer"

        /** How long the push at sign-out may start new requests. */
        const val SIGN_OUT_PUSH_MILLIS = 15_000L

        /** Each request in that push, end to end. */
        const val PUSH_CALL_SECONDS = 10L

        /** An AI reply report sent from its sheet, end to end (row 102). */
        const val REPORT_SEND_SECONDS = 20L

        /** A report download, end to end. See [reports]. */
        const val REPORT_CALL_SECONDS = 150L

        /** The SharedPreferences file Fundi Bora's M-Pesa answers lived in until v0.7.1. */
        const val RETIRED_MPESA_PREFS = "fundi_mpesa"
    }
}
