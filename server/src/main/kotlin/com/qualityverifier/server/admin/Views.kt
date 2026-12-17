package com.qualityverifier.server.admin

import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.HTML
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.body
import kotlinx.html.br
import kotlinx.html.button
import kotlinx.html.code
import kotlinx.html.div
import kotlinx.html.form
import com.qualityverifier.domain.Audience
import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.domain.AssessmentLanguage
import com.qualityverifier.text.AiReplyLabels
import com.qualityverifier.domain.VerdictLevel
import com.qualityverifier.domain.VerdictSwatches
import com.qualityverifier.domain.QualityRecord
import kotlinx.html.option
import kotlinx.html.select
import com.qualityverifier.server.api.ApiKeyRow
import com.qualityverifier.server.db.TesterFeedback
import io.ktor.http.encodeURLParameter
import kotlinx.html.dl
import kotlinx.html.dt
import kotlinx.html.dd
import kotlinx.html.id
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.head
import kotlinx.html.header
import kotlinx.html.input
import kotlinx.html.main
import kotlinx.html.strong
import kotlinx.html.hiddenInput
import kotlinx.html.img
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.link
import kotlinx.html.meta
import kotlinx.html.nav
import kotlinx.html.p
import kotlinx.html.radioInput
import kotlinx.html.span
import kotlinx.html.style
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.textInput
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.title
import kotlinx.html.tr
import kotlinx.html.ul
import kotlinx.html.unsafe
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt
import java.time.format.DateTimeFormatter

/**
 * The portal's markup.
 *
 * kotlinx.html rather than a template string, and the reason is escaping: every page here
 * renders text a customer typed or a name they chose, and `+"..."` escapes by default
 * whereas a string template does not. Getting that wrong on a page that also holds a CSRF
 * token would be a stored-XSS-to-account-takeover chain.
 *
 * No JavaScript and no build step. Forms post, pages render. On a 3.7 GB box shared with
 * Postgres, and for three people, anything more is cost without benefit.
 */
private val TIMESTAMP: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM yyyy HH:mm").withZone(ZoneId.of("Africa/Nairobi"))

/** East African time throughout: it is when the assessments actually happened. */
fun Instant.readable(): String = TIMESTAMP.format(this)

/**
 * The four verdict badge rules, generated from the same swatches the phone's theme reads.
 *
 * Light scheme only: the portal has no dark mode, and a reviewer is comparing what the
 * customer saw rather than matching their own screen.
 */
private val verdictLevelCss: String =
    VerdictLevel.entries.joinToString("\n") { level ->
        val swatch = VerdictSwatches.of(level, dark = false)
        "  .${levelClass(level)} { background:${swatch.container}; color:${swatch.onContainer}; }"
    }

/** `internal` so VerdictPaletteTest can assert the generated verdict rules land in it. */
internal val CSS = """
  :root { --ink:#241a12; --paper:#faf6f1; --line:#e2d6c8; --accent:#7b4b2a; --muted:#6b5b4d;
          --tag-bg:#e8dccb; --tag-fg:#5c4326; }
  * { box-sizing:border-box; }
  body { margin:0; font:16px/1.5 system-ui,-apple-system,Segoe UI,sans-serif;
         color:var(--ink); background:var(--paper); }
  header { background:#fff; border-bottom:1px solid var(--line); padding:0 24px; }
  header .row { display:flex; align-items:center; gap:24px; max-width:1100px; margin:0 auto;
                min-height:56px; flex-wrap:wrap; }
  header strong { letter-spacing:.08em; }
  nav a { color:var(--muted); text-decoration:none; padding:8px 0; margin-right:18px;
          display:inline-block; }
  nav a:hover, nav a.on { color:var(--accent); border-bottom:2px solid var(--accent); }
  main { max-width:1100px; margin:0 auto; padding:24px; }
  h1 { font-size:22px; margin:0 0 4px; } h2 { font-size:17px; margin:28px 0 8px; }
  .sub { color:var(--muted); margin:0 0 20px; }
  table { width:100%; border-collapse:collapse; background:#fff; border:1px solid var(--line);
          border-radius:8px; overflow:hidden; }
  th { text-align:left; font-size:12px; text-transform:uppercase; letter-spacing:.06em;
       color:var(--muted); padding:10px 12px; border-bottom:1px solid var(--line); }
  td { padding:10px 12px; border-bottom:1px solid #f0e8de; vertical-align:top; }
  tr:last-child td { border-bottom:none; }
  form.inline { display:inline; }
  input[type=text], input[type=password], input[type=email] {
      padding:9px 10px; border:1px solid var(--line); border-radius:6px; font:inherit;
      background:#fff; min-width:220px; }
  button { padding:9px 14px; border:none; border-radius:6px; background:var(--accent);
           color:#fff; font:inherit; cursor:pointer; }
  button.quiet { background:#efe6da; color:var(--ink); }
  .card { background:#fff; border:1px solid var(--line); border-radius:8px; padding:20px;
          max-width:420px; }
  .turn { background:#fff; border:1px solid var(--line); border-radius:8px; padding:14px 16px;
          margin-bottom:12px; }
  .turn.user { background:#f4ece2; }
  .who { font-size:12px; text-transform:uppercase; letter-spacing:.06em; color:var(--muted);
         margin-bottom:6px; }
  .text { white-space:pre-wrap; }
  .shots { display:flex; flex-wrap:wrap; gap:8px; margin-top:10px; }
  .shots img { width:180px; height:180px; object-fit:cover; border-radius:6px;
               border:1px solid var(--line); }
  .warn { background:#fdf1e4; border:1px solid #e7c9a5; border-radius:6px; padding:10px 12px;
          margin-bottom:16px; }
  .err { background:#fdeaea; border:1px solid #e7b0b0; border-radius:6px; padding:10px 12px;
         margin-bottom:16px; }
  .muted { color:var(--muted); } .mono { font-family:ui-monospace,Menlo,monospace; font-size:13px; }
  /* Padding is part of the code: the quiet zone is white and needs somewhere to sit. */
  .qr { margin:16px 0; padding:8px; background:#fff; display:inline-block; border-radius:4px; }
  .check { display:block; margin:12px 0; font-weight:400; }
  .tag { background:var(--tag-bg); color:var(--tag-fg); border-radius:3px; padding:1px 6px;
         font-size:11px; margin-left:6px; text-transform:uppercase; letter-spacing:.04em; }
  .critique dt { font-weight:600; margin-top:10px; }
  .critique dd { margin:2px 0 0 0; }
  .pager { margin-top:16px; display:flex; gap:12px; }
  /* An assistant turn, drawn as the handset draws it — see TurnView.kt. The level
     colours are generated from VerdictSwatches, the same values the phone's theme reads:
     a reviewer comparing this page with a phone in their other hand has to see the same
     verdict, and a hand-copied hex is a promise nothing enforces. */
$verdictLevelCss
  .verdict { display:flex; flex-direction:column; gap:10px; }
  .vcard { border:1px solid var(--line); border-radius:8px; padding:14px 16px; background:#fff; }
  .vcard.plan, .vcard.vquiet { background:#f7f2ea; }
  .vlabel { font-size:11px; font-weight:700; text-transform:uppercase; letter-spacing:.07em;
            opacity:.75; }
  .vlabel.sub { margin-top:12px; }
  /* A step larger than the body text, as on the phone: the headline is the one line
     somebody reads if they read nothing else. */
  .vhead { font-size:20px; font-weight:600; margin-top:6px; }
  .vhead.small { font-size:17px; }
  .vsum { margin:8px 0 0; }
  .sev { display:inline-block; border-radius:4px; padding:2px 7px; font-size:11px;
         font-weight:700; text-transform:uppercase; letter-spacing:.04em; }
  .field { margin:0; } .field dt { font-size:11px; font-weight:700; text-transform:uppercase;
           letter-spacing:.06em; color:var(--muted); margin-top:10px; }
  .field dd { margin:2px 0 0; }
  .vcard ul, .vcard ol { margin:6px 0 0; padding-left:20px; }
  .vcard li { margin:5px 0; }
  .chips { display:flex; flex-wrap:wrap; gap:6px; align-items:center; margin-top:10px; }
  .chip { border:1px solid var(--line); background:#fff; border-radius:14px;
          padding:3px 10px; font-size:13px; }
  .md > :first-child { margin-top:0; } .md > :last-child { margin-bottom:0; }
  .md p { margin:0 0 10px; white-space:pre-wrap; }
  .md h3 { font-size:16px; margin:14px 0 6px; } .md h4 { font-size:14px; margin:12px 0 6px; }
  .md ul, .md ol { margin:0 0 10px; padding-left:22px; }
  .md li.ind { margin-left:18px; }
  .md code { background:#f2ece3; border-radius:3px; padding:1px 4px;
             font-family:ui-monospace,Menlo,monospace; font-size:.9em; }
  .mdlink { text-decoration:underline dotted; }
  /* Two sentences per cell, so they need room to wrap without stretching the table. */
  .qrec { max-width:320px; font-size:13px; line-height:1.45; }
  .qrec div + div { margin-top:4px; }
  .raw { margin-top:12px; }
  .raw summary { font-size:12px; color:var(--muted); cursor:pointer; }
  .raw .text { margin-top:8px; padding:10px 12px; background:#f7f2ea;
               border:1px solid var(--line); border-radius:6px;
               font-family:ui-monospace,Menlo,monospace; font-size:12px; }
"""

fun HTML.page(heading: String, session: AdminSession?, current: String = "", block: FlowContent.() -> Unit) {
    head {
        meta(charset = "utf-8")
        meta(name = "viewport", content = "width=device-width, initial-scale=1")
        // Nothing on these pages is for anyone else, and a portal that shows customer
        // photographs should not be sitting in a shared proxy cache.
        meta(name = "robots", content = "noindex, nofollow")
        title { +"$heading — Kagua admin" }
        style { unsafe { +CSS } }
        link(rel = "icon", href = "data:,")
    }
    body {
        if (session != null) {
            header {
                div("row") {
                    strongText("KAGUA ADMIN")
                    nav {
                        navLink("/admin", "Overview", current == "home")
                        navLink("/admin/assessments", "Assessments", current == "assessments")
                        navLink("/admin/users", "Users", current == "users")
                        navLink("/admin/ai-reports", "AI reply reports", current == "ai-reports")
                        navLink("/admin/invites", "Invites", current == "invites")
                        navLink("/admin/admins", "Admins", current == "admins")
                        navLink("/admin/api-keys", "API keys", current == "api-keys")
                        navLink("/admin/audit", "Audit", current == "audit")
                    }
                    div {
                        span("muted") { +session.email }
                        +" "
                        form(action = "/admin/logout", method = kotlinx.html.FormMethod.post, classes = "inline") {
                            hiddenInput(name = "csrf") { value = session.csrfToken }
                            button(type = ButtonType.submit, classes = "quiet") { +"Sign out" }
                        }
                    }
                }
            }
        }
        main {
            h1 { +heading }
            block()
        }
    }
}

private fun FlowContent.strongText(text: String) = strong { +text }

private fun FlowContent.navLink(href: String, text: String, on: Boolean) {
    a(href = href, classes = if (on) "on" else null) { +text }
}

fun FlowContent.subtitle(text: String) = p("sub") { +text }

fun FlowContent.warning(text: String) = div("warn") { +text }

fun FlowContent.errorBox(text: String) = div("err") { +text }

/** A form that carries the CSRF token. Every mutating form on the portal uses this. */
fun FlowContent.postForm(
    action: String,
    session: AdminSession,
    inline: Boolean = false,
    block: FlowContent.() -> Unit,
) {
    form(action = action, method = kotlinx.html.FormMethod.post, classes = if (inline) "inline" else null) {
        hiddenInput(name = "csrf") { value = session.csrfToken }
        block()
    }
}

fun FlowContent.labelledField(
    caption: String,
    field: String,
    type: InputType = InputType.text,
    initial: String = "",
) {
    p {
        label { +caption }
        br()
        input(type = type, name = field) { value = initial }
    }
}

/** Prev/next links. Offset paging: fine for tables nobody scrolls to the end of. */
fun FlowContent.pager(base: String, offset: Int, limit: Int, hasMore: Boolean) {
    div("pager") {
        if (offset > 0) {
            a(href = "$base?offset=${(offset - limit).coerceAtLeast(0)}") { +"← Newer" }
        }
        if (hasMore) a(href = "$base?offset=${offset + limit}") { +"Older →" }
    }
}

// --------------------------------------------------------------------- pages

fun HTML.loginPage(error: String?) = page("Sign in", null) {
    div("card") {
        if (error != null) errorBox(error)
        form(action = "/admin/login", method = kotlinx.html.FormMethod.post) {
            labelledField("Email", "email", InputType.email)
            labelledField("Password", "password", InputType.password)
            button(type = ButtonType.submit) { +"Continue" }
        }
    }
}

fun HTML.twoFactorPage(error: String?, enrolment: Enrolment?) =
    page(if (enrolment != null) "Set up your authenticator" else "Two-factor code", null) {
        div("card") {
            if (error != null) errorBox(error)
            if (enrolment != null) {
                p {
                    +"Scan this with an authenticator app, then enter the code it shows. "
                    +"You will not be able to see it again."
                }
                qrCode(enrolment.uri)
                p("muted") {
                    +"Cannot scan? Type this into the app instead:"
                    br()
                    span("mono") { +enrolment.secret }
                }
            }
            form(action = "/admin/2fa", method = kotlinx.html.FormMethod.post) {
                labelledField("Six-digit code", "code")
                label("check") {
                    input(type = InputType.checkBox, name = "remember")
                    +" Remember this browser for 30 days"
                }
                p("muted") {
                    +"Only on a computer you control. It skips the code, not the password — "
                    +"and it can be undone from the Admins page."
                }
                button(type = ButtonType.submit) { +"Sign in" }
            }
        }
    }

data class Enrolment(val secret: String, val uri: String)

/**
 * The enrolment QR, inline.
 *
 * `unsafe` is doing something genuinely unsafe, so the path data is checked against a
 * strict pattern before it is emitted. [Qr] builds it from integers and the characters
 * `Mhvz,-` and nothing else, so the check should never fire — which is the point: if a
 * future change ever routes user input through here, this fails closed and falls back to
 * the typed secret rather than injecting markup into a page that renders customer text.
 */
private fun FlowContent.qrCode(uri: String) {
    val qr = runCatching { Qr.encode(uri) }.getOrNull()
    if (qr == null || !SAFE_PATH.matches(qr.pathData)) {
        // No QR is a worse experience, not a broken one: the secret is shown below either
        // way, so enrolment still completes by typing.
        p("muted") { +"(Could not draw the QR code — use the secret below.)" }
        return
    }
    div("qr") {
        unsafe {
            +"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${qr.modules} ${qr.modules}" """
            +"""width="220" height="220" shape-rendering="crispEdges" role="img" """
            +"""aria-label="Authenticator enrolment QR code">"""
            // White behind the code, always. A dark-mode browser inverting the page would
            // otherwise leave a code no scanner can read.
            +"""<rect width="${qr.modules}" height="${qr.modules}" fill="#fff"/>"""
            +"""<path d="${qr.pathData}" fill="#000"/></svg>"""
        }
    }
}

private val SAFE_PATH = Regex("[Mhvz0-9,\\-]*")


fun HTML.overviewPage(session: AdminSession, counts: Overview) = page("Overview", session, "home") {
    subtitle("What is in the system right now.")
    table {
        tbody {
            countRow("Accounts", counts.users)
            countRow("Assessments", counts.sessions)
            countRow("Assessments today", counts.sessionsToday)
            countRow("Photos stored", counts.photos)
            countRow("Invite codes unused", counts.unusedInvites)
        }
    }
    // Row 102: a link, so a report waiting to be read is one click from the home page.
    p { a(href = "/admin/ai-reports") { +"AI reply reports, last 7 days: ${counts.aiReportsLastWeek}" } }
    h2 { +"Recently" }
    if (counts.recentAudit.isEmpty()) {
        p("muted") { +"Nothing yet." }
    } else {
        table {
            thead { tr { th { +"When" }; th { +"Who" }; th { +"Did" }; th { +"To" } } }
            tbody {
                counts.recentAudit.forEach { entry ->
                    tr {
                        td { +entry.createdAt.readable() }
                        td { +entry.adminEmail }
                        td { +entry.action }
                        td("mono") { +(entry.target ?: "") }
                    }
                }
            }
        }
    }
}

data class Overview(
    val users: Int,
    val sessions: Int,
    val sessionsToday: Int,
    val photos: Int,
    val unusedInvites: Int,
    val recentAudit: List<AuditRow>,
    /** AI reply reports received in the last seven days (V48, row 102). */
    val aiReportsLastWeek: Int = 0,
)

private fun kotlinx.html.TBODY.countRow(label: String, value: Int) {
    tr { td { +label }; td { strongText(value.toString()) } }
}

fun HTML.usersPage(
    session: AdminSession,
    page: Page<UserRow>,
    offset: Int,
    limit: Int,
    search: String?,
    notice: String? = null,
    /** The pieces behind each account's two rates. Absent means nothing assessed yet. */
    quality: Map<String, List<QualityRecord.Piece>> = emptyMap(),
    /** Which app is being shown, or null for both. */
    audience: Audience? = null,
    /** Whether live Fundi Bora rows offer "Delete ExpenseLog records" (row 89). */
    expenseLog: Boolean = false,
) =
    page("Users", session, "users") {
        subtitle("Everyone with an account, newest first.")
        if (notice != null) warning(notice)
        form(action = "/admin/users", method = kotlinx.html.FormMethod.get) {
            // "full": the number is put in its stored form only when it is whole (row 73).
            textInput(name = "q") { value = search ?: ""; placeholder = "full phone number, name or business" }
            +" "
            button(type = ButtonType.submit, classes = "quiet") { +"Search" }
        }
        audienceFilter("/admin/users", audience, search?.let { "q" to it })
        br()
        table {
            thead {
                tr {
                    th { +"Phone" }; th { +"App" }; th { +"Name" }; th { +"Type" }
                    th { +"Business" }
                    th { +"Assessments" }; th { +"Quality record" }
                    th { +"Joined" }; th { +"Evaluator" }; th { +"Delete" }
                }
            }
            tbody {
                page.items.forEach { user ->
                    tr {
                        td {
                            // A deleted account keeps its row and loses its phone, name
                            // and business — that is what anonymising is. The assessments
                            // stay, which is the point: the research record outlives the
                            // profile.
                            if (user.shopOfUserId != null) {
                                // A Fundi Bora account's Kagua shop (V43, row 53) has no
                                // number: it signs in with the Fundi Bora account's.
                                +(user.shopOfPhone ?: "—")
                                span("muted") { +" (via Fundi Bora)" }
                            } else {
                                +(user.phone ?: "—")
                            }
                            if (user.deleted) span("muted") { +" (deleted)" }
                        }
                        td {
                            appTag(user.audience)
                            if (user.shopMode) {
                                +" "
                                span("tag") { +"shop tablet" }
                            }
                            user.shopOfUserId?.let { owner ->
                                +" "
                                a(href = "/admin/assessments?user=$owner") {
                                    attributes["title"] = "The Fundi Bora account this shop signs in with: $owner"
                                    +"its Fundi Bora account's assessments"
                                }
                            }
                        }
                        td { +(user.name ?: "—") }
                        td { +(user.accountType ?: "—") }
                        td { +(user.businessName ?: "—") }
                        td {
                            if (user.assessments > 0) {
                                a(href = "/admin/assessments?user=${user.id}") { +user.assessments.toString() }
                            } else +"0"
                        }
                        td("qrec") { qualityRecord(quality[user.id].orEmpty()) }
                        td { +user.createdAt.readable() }
                        td {
                            if (user.deleted) {
                                span("muted") { +"—" }
                            } else {
                                // The current state is the label on the button's opposite:
                                // one control, and no way to misread which way it will go.
                                if (user.isTester) span("tag") { +"evaluator" }
                                postForm("/admin/users/${user.id}/tester", session, inline = true) {
                                    hiddenInput(name = "tester") {
                                        value = if (user.isTester) "0" else "1"
                                    }
                                    button(type = ButtonType.submit, classes = "quiet") {
                                        +if (user.isTester) "Make customer" else "Make evaluator"
                                    }
                                }
                            }
                        }
                        // Row 73. A link, not a form: opening the confirmation page changes
                        // nothing, and the page is where the admin says how the request was
                        // confirmed.
                        td {
                            if (user.deleted) {
                                span("muted") { +"—" }
                            } else {
                                a(href = "/admin/users/${user.id}/delete") { +"Delete account" }
                                // Row 89: ExpenseLog signs in with Fundi Bora accounts only.
                                if (expenseLog && user.audience == Audience.FUNDI) {
                                    br()
                                    a(href = "/admin/users/${user.id}/delete-expenselog-records") {
                                        +"Delete ExpenseLog records"
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        pager("/admin/users", offset, limit, page.hasMore)
    }

/**
 * What an admin entered on a Delete page (rows 73 and 89), kept so a refused page can be
 * shown again with it: the word typed, the confirmation method chosen, and what was missing.
 */
data class DeletionAnswer(
    val typed: String = "",
    val confirmedBy: String? = null,
    val problems: List<String> = emptyList(),
)

/**
 * "How was the request confirmed?" (rows 73 and 89): the value the audit line stores, and
 * its label. None is chosen in advance, so the admin has to say.
 */
val CONFIRMATION_METHODS: List<Pair<String, String>> = listOf(
    "call" to "Call",
    "message" to "Message",
    "internal" to "DIL's own test account",
)

/**
 * The confirmation page for deleting an account (row 73).
 *
 * A form the server checks rather than a script that asks, because these pages run no
 * JavaScript. The word to type is the account's own app, and the server compares it with the
 * account it reads, never with anything on the page.
 */
fun HTML.deleteAccountPage(session: AdminSession, account: AccountForDeletion, answer: DeletionAnswer) {
    val user = account.user
    val app = appName(user.audience)
    page("Delete this $app account", session, "users") {
        if (answer.problems.isNotEmpty()) errorBox((answer.problems + "Nothing was deleted.").joinToString(" "))
        div("card") {
            p { +"App: $app · Name: ${user.name ?: "—"} · Number: ${numberLine(user)}" }
            p {
                +"Deleting removes the phone number, name, business details, and password, and "
                +"signs the account out of every phone. It cannot be undone. The assessments "
                +"and photos stay, under a random ID."
            }
            // What anonymise_user clears for a Fundi Bora account beyond the profile (V43).
            if (user.audience == Audience.FUNDI) {
                p {
                    +"Deleting also removes its ExpenseLog records, its workers' names and "
                    +"numbers, and its studio names."
                }
            }
            if (account.hasLiveShop) {
                p { +"This account's Kagua shop account is deleted with it, and its tablet is signed out." }
            }
            if (user.shopOfUserId != null) {
                p { +"The Fundi Bora account on this number is not deleted." }
            }
            confirmationForm("/admin/users/${user.id}/delete", session, app, answer, "Delete account")
        }
    }
}

/**
 * The confirmation page for deleting an account's ExpenseLog records (row 89). The account
 * stays; the phone keeps its payments, since nothing tells it.
 */
fun HTML.deleteExpenseLogPage(session: AdminSession, account: AccountForDeletion, answer: DeletionAnswer) {
    val user = account.user
    page("Delete this account's ExpenseLog records", session, "users") {
        if (answer.problems.isNotEmpty()) errorBox((answer.problems + "Nothing was deleted.").joinToString(" "))
        div("card") {
            p { +"App: ${appName(user.audience)} · Name: ${user.name ?: "—"} · Number: ${numberLine(user)}" }
            p {
                +"The server holds ${expenseLogCounts(account.expenseLogPayments, account.expenseLogDailyCounts)} "
                +"for this account. Deleting removes them and turns sending off. The account stays. "
                +"ExpenseLog keeps the payments on the person's phone."
            }
            confirmationForm(
                "/admin/users/${user.id}/delete-expenselog-records", session, "ExpenseLog", answer,
                "Delete ExpenseLog records",
            )
        }
    }
}

/**
 * "212 ExpenseLog payments and 14 daily counts" (row 89), as ExpenseLog itself calls them: a
 * daily count is one day's count, for one network, of money messages it could not read.
 */
fun expenseLogCounts(payments: Int, dailyCounts: Int): String =
    "$payments ExpenseLog ${if (payments == 1) "payment" else "payments"} and " +
        "$dailyCounts ${if (dailyCounts == 1) "daily count" else "daily counts"}"

/**
 * The Number line of a Delete page. A Fundi Bora account's Kagua shop (V43, row 53) has no
 * number of its own, so it shows the Fundi Bora account's, said as such, as the list does.
 */
private fun numberLine(user: UserRow): String =
    if (user.shopOfUserId != null) "${user.shopOfPhone ?: "—"} (the Fundi Bora account's number)"
    else user.phone ?: "—"

/** The typed word, the confirmation method, the button and Cancel: both Delete pages' form. */
private fun FlowContent.confirmationForm(
    action: String,
    session: AdminSession,
    word: String,
    answer: DeletionAnswer,
    buttonText: String,
) {
    postForm(action, session) {
        p {
            label {
                +"Type "
                strong { +word }
                +" to confirm:"
                br()
                textInput(name = "confirm") {
                    value = answer.typed
                    attributes["autocomplete"] = "off"
                }
            }
        }
        p { +"How was the request confirmed?" }
        CONFIRMATION_METHODS.forEach { (method, caption) ->
            label("check") {
                radioInput(name = "confirmed_by") {
                    value = method
                    checked = answer.confirmedBy == method
                }
                +" $caption"
            }
        }
        button(type = ButtonType.submit) { +buttonText }
        +" "
        a(href = "/admin/users") { +"Cancel" }
    }
}

fun HTML.assessmentsPage(
    session: AdminSession,
    page: Page<AdminSessionRow>,
    offset: Int,
    limit: Int,
    testersOnly: Boolean = false,
    audience: Audience? = null,
) = page("Assessments", session, "assessments") {
    subtitle("Every assessment, newest first. Open one to read the conversation.")
    p {
        // A link rather than a form: it is one boolean in the URL, so it stays bookmarkable
        // and survives paging.
        if (testersOnly) {
            +"Showing evaluators only. "
            a(href = "/admin/assessments") { +"Show everything" }
        } else {
            +"Showing everything. "
            a(href = "/admin/assessments?testers=1") { +"Show evaluators only" }
        }
    }
    audienceFilter(
        "/admin/assessments",
        audience,
        "testers".takeIf { testersOnly }?.let { it to "1" },
    )
    table {
        thead {
            tr {
                th { +"When" }; th { +"App" }; th { +"Item" }; th { +"Account" }
                th { +"Turns" }
                th { +"Photos" }; th { +"Verdict" }; th { +"Review" }
            }
        }
        tbody {
            page.items.forEach { row ->
                tr {
                    td { a(href = "/admin/assessments/${row.id}") { +row.createdAt.readable() } }
                    td { appTag(row.audience) }
                    td { +row.itemTypeId }
                    td {
                        +(row.userPhone ?: "—")
                        if (row.userName != null) span("muted") { +" ${row.userName}" }
                        // Marked in the list as well as filterable: somebody scanning
                        // everything needs to know which rows are staff runs, or a pilot
                        // finding quietly includes our own walkthroughs.
                        if (row.byTester) span("tag") { +"evaluator" }
                    }
                    td { +row.messageCount.toString() }
                    td { +row.photoCount.toString() }
                    td {
                        +(row.verdictLevelId ?: "—")
                        if (row.clientDeleted) span("muted") { +" · deleted by user" }
                    }
                    td {
                        if (row.hasTesterFeedback) {
                            a(href = "/admin/assessments/${row.id}#critique") { +"reviewed" }
                        } else if (row.byTester) {
                            span("muted") { +"not yet" }
                        } else {
                            span("muted") { +"—" }
                        }
                    }
                }
            }
        }
    }
    pager("/admin/assessments", offset, limit, page.hasMore)
}

/**
 * "AI reply reports" (V48, row 102): every report of a problem with a reply Claude wrote,
 * newest first, paged as the other lists are. Each row links its account to the account's row
 * on the Users page (the search finds an account by its id), or says "deleted", and its reply
 * to the assessment's page. The reasons read as the sheet's English; the note is escaped by
 * `+`, as every user's text on these pages is.
 */
fun HTML.aiReportsPage(
    session: AdminSession,
    page: Page<AiReportRow>,
    offset: Int,
    limit: Int,
) = page("AI reply reports", session, "ai-reports") {
    if (page.items.isEmpty() && offset == 0) {
        p("muted") { +"No reports yet." }
        return@page
    }
    table {
        thead {
            tr {
                th { +"Received" }; th { +"App" }; th { +"Reason" }; th { +"Shown in" }
                th { +"Note" }; th { +"Account" }; th { +"Reply" }
            }
        }
        tbody {
            page.items.forEach { row ->
                tr {
                    td { +row.createdAt.readable() }
                    td { appTag(row.audience) }
                    td { +(AiReportReason.fromId(row.reason)?.let(AiReplyLabels.ENGLISH::reason) ?: row.reason) }
                    // The language's own name, as the intake shows it; a code no build knows as it is.
                    td { +(AssessmentLanguage.entries.firstOrNull { it.code == row.shownLanguage }?.ownName ?: row.shownLanguage) }
                    td { +(row.note ?: "") }
                    td("mono") {
                        val account = row.userId
                        if (row.accountDeleted || account == null) {
                            span("muted") { +"deleted" }
                        } else {
                            a(href = "/admin/users?q=${account.encodeURLParameter()}") { +account }
                        }
                    }
                    td("mono") { a(href = "/admin/assessments/${row.sessionId}") { +row.sessionId } }
                }
            }
        }
    }
    pager("/admin/ai-reports", offset, limit, page.hasMore)
}

fun HTML.conversationPage(
    session: AdminSession,
    header: AdminSessionRow,
    turns: List<AdminMessageRow>,
    critique: TesterFeedback? = null,
) = page("Assessment", session, "assessments") {
    // The app beside the number: one number may hold a Kagua and a Fundi Bora account (V38).
    subtitle(
        "${header.itemTypeId} · ${header.userPhone ?: "unknown account"} " +
            "(${appName(header.audience)}) · " + header.createdAt.readable(),
    )
    if (header.clientDeleted) {
        warning(
            "The customer deleted this assessment. It is kept for seven days from that " +
                "point and then removed for good.",
        )
    }
    if (header.byTester) {
        // Said plainly at the top, because reading a staff walkthrough as a pilot finding
        // is the mistake this whole flag exists to prevent.
        warning("One of our evaluators, not a customer. Exclude from pilot findings.")
    }
    header.locationLine()?.let { line ->
        p("sub") {
            +line
            +" "
            // OpenStreetMap rather than Google: no key, no tracking of which admin looked
            // at which workshop, and it renders the informal roads around Nairobi better
            // than the alternatives do.
            a(
                href = "https://www.openstreetmap.org/?mlat=${header.latitude}" +
                    "&mlon=${header.longitude}#map=17/${header.latitude}/${header.longitude}",
            ) { +"open the map" }
        }
    }
    critique?.let { testerCritique(it) }
    turns.forEach { turn ->
        div(if (turn.role == "USER") "turn user" else "turn") {
            div("who") { +"${turn.role.lowercase()} · ${turn.createdAt.readable()}" }
            // A customer's turn is what they typed, shown as typed. An assistant's turn
            // is drawn the way the handset draws it — see assistantBody — because until
            // it was, the verdict arrived on this page as the raw JSON of a fenced block.
            if (turn.role == "USER") {
                div("text") { +turn.text }
            } else {
                assistantBody(turn.text)
            }
            if (turn.photoHashes.isNotEmpty()) {
                div("shots") {
                    turn.photoHashes.forEach { sha ->
                        // Shown, not hidden behind a click. Judging whether an assessment
                        // was accurate means looking at what the assistant was looking at,
                        // and these are workshop photographs read by academics in offices.
                        a(href = "/admin/photos/$sha") {
                            img(src = "/admin/photos/$sha", alt = "Photo from this turn") {
                                attributes["loading"] = "lazy"
                            }
                        }
                    }
                }
            }
        }
    }
    h2 { +"Export" }
    p("muted") { +"Photos are left out unless you ask for them." }
    ul {
        li { a(href = "/admin/export/assessment/${header.id}") { +"This conversation as JSON" } }
        li {
            a(href = "/admin/export/assessment/${header.id}?photos=true") {
                +"This conversation as JSON, photos included"
            }
        }
    }
}

/**
 * The two sentences a maker's record is judged on.
 *
 * Two rates rather than one score, because they answer different questions and a shop can
 * be strong at one and weak at the other: whether it avoids mistakes, and what happens
 * when it makes one. A shop that slips sometimes but reliably puts it right is a different
 * proposition from one that does not, and an average would hide that.
 *
 * The denominator is stated rather than assumed. "3 of 10" for a maker with four pieces
 * would read as seven failures that never happened, so under ten the sentence says how
 * many there actually were.
 *
 * English only, and formatted here rather than in ReportLabels, because this is the admin
 * portal and admins read English. The producer app will need both languages and should
 * take these strings into the label sets when it does — see docs/fundi-bora.md.
 */
private fun FlowContent.qualityRecord(pieces: List<QualityRecord.Piece>) {
    val clean = QualityRecord.firstTimeClean(pieces)
    val repairs = QualityRecord.repairsConfirmed(pieces)

    if (!clean.hasData) {
        // Not "0 of 0", which would read as a judgement on somebody who has not started.
        span("muted") { +"Nothing assessed yet" }
        return
    }

    div {
        val scope = if (clean.outOf >= QualityRecord.WINDOW) {
            "the last ${QualityRecord.WINDOW} pieces"
        } else {
            "${clean.outOf} ${if (clean.outOf == 1) "piece" else "pieces"}"
        }
        +"${clean.count} of $scope came back with no defects the first time."
    }
    div {
        if (!repairs.hasData) {
            // A maker with nothing flagged has no repair rate, and saying "0 of 0 repaired"
            // about a flawless run would be actively wrong.
            span("muted") { +"No defects flagged yet." }
        } else {
            val flagged = if (repairs.outOf >= QualityRecord.WINDOW) {
                "the last ${QualityRecord.WINDOW} pieces"
            } else {
                "the ${repairs.outOf} ${if (repairs.outOf == 1) "piece" else "pieces"}"
            }
            // Built first, then emitted: kotlinx.html's unaryPlus takes one string, and
            // concatenating across it does not parse.
            val verb = if (repairs.count == 1) "was" else "were"
            val sentence =
                "Of $flagged with a defect flagged, ${repairs.count} $verb confirmed repaired."
            +sentence
        }
    }
}

/**
 * "Recorded at -0.31274, 32.58219 (±12 m)", or null when there is no point.
 *
 * The accuracy travels with the coordinates rather than being dropped: a fix good to
 * twelve metres and one good to two kilometres read identically without it, and only one
 * of them places a shop. Five decimal places is about a metre, which is finer than any
 * fix here will be — more would be inventing precision.
 */
private fun AdminSessionRow.locationLine(): String? {
    val lat = latitude ?: return null
    val lon = longitude ?: return null
    val point = "%.5f, %.5f".format(lat, lon)
    val accuracy = locationAccuracyM?.let { " (±${it.roundToInt()} m)" }.orEmpty()
    return "Recorded at $point$accuracy"
}

/**
 * Which app a row belongs to.
 *
 * Kagua is written plain and Fundi Bora is tagged, rather than tagging both. Nearly every
 * row is Kagua's, and a badge on every line is a badge nobody reads — the point of the
 * column is that the producer rows stand out.
 */
private fun FlowContent.appTag(audience: Audience) {
    if (audience == Audience.BUYER) +appName(audience) else span("tag") { +appName(audience) }
}

/**
 * Links to narrow a list to one app, or back to both.
 *
 * Links rather than a form, like the evaluators filter beside it: the state is one value
 * in the URL, so it stays bookmarkable and survives paging. [keep] carries whatever other
 * filter the page already has, so choosing an app does not silently clear it.
 *
 * [keep] is encoded because on the Users page it is the search box, as typed (row 101).
 * Written raw, a search for "Tables & Chairs" came back as "Tables " once an app was
 * chosen, "#12" as nothing, and a "+" as a space.
 */
private fun FlowContent.audienceFilter(
    path: String,
    selected: Audience?,
    keep: Pair<String, String>? = null,
) {
    fun href(audience: Audience?): String {
        val query = listOfNotNull(
            keep?.let { "${it.first.encodeURLParameter()}=${it.second.encodeURLParameter()}" },
            audience?.let { "app=${it.id}" },
        )
        return path + if (query.isEmpty()) "" else "?" + query.joinToString("&")
    }
    p {
        +"App: "
        if (selected == null) strongText("Both") else a(href = href(null)) { +"Both" }
        Audience.entries.forEach { audience ->
            +" · "
            if (selected == audience) {
                strongText(appName(audience))
            } else {
                a(href = href(audience)) { +appName(audience) }
            }
        }
    }
}

/** The app an audience belongs to, as somebody handing out a code would name it. */
fun appName(audience: Audience): String = when (audience) {
    Audience.BUYER -> "Kagua"
    Audience.FUNDI -> "Fundi Bora"
}

/** What a person of this audience is called. */
fun audienceNoun(audience: Audience): String = when (audience) {
    Audience.BUYER -> "customer"
    Audience.FUNDI -> "fundi"
}

fun HTML.invitesPage(session: AdminSession, invites: List<InviteRow>, notice: String?) =
    page("Invite codes", session, "invites") {
        subtitle("A code is needed to create an account. Sign-in does not use one.")
        if (notice != null) warning(notice)
        div("card") {
            postForm("/admin/invites", session) {
                labelledField("Who is it for", "label")
                // The only place an account's app is ever decided. Registration reads it
                // off the code, and no client may ask for one — so a code created here
                // for the wrong app means handing somebody an account in the wrong app.
                label {
                    +"Which app"
                    select {
                        name = "audience"
                        Audience.entries.forEach { audience ->
                            option {
                                value = audience.id
                                selected = audience == Audience.BUYER
                                +appName(audience)
                            }
                        }
                    }
                }
                p("muted") {
                    +"The two apps have entirely separate accounts. A code for one cannot "
                    +"create an account on the other, and this cannot be changed afterwards."
                }
                label("check") {
                    input(type = InputType.checkBox, name = "tester")
                    +" This is one of our evaluators"
                }
                p("muted") {
                    +"Evaluators are asked what they made of the assistant after each "
                    +"assessment, get a higher daily allowance, and can be filtered out of "
                    +"pilot findings. Independent of the app — an evaluator can be testing "
                    +"either one."
                }
                label("check") {
                    input(type = InputType.checkBox, name = "shop")
                    +" This is for a shop's tablet (Kagua only)"
                }
                p("muted") {
                    +"The shop owner registers Kagua on the tablet DIL gives the shop. The "
                    +"tablet deletes each customer's assessment when they finish, shows no "
                    +"history and no Share, and asks for the account's password before the "
                    +"owner's controls. Every assessment is still kept here. This cannot be "
                    +"changed afterwards."
                }
                button(type = ButtonType.submit) { +"Create a code" }
            }
        }
        br()
        table {
            thead {
                tr {
                    th { +"Code" }; th { +"For" }; th { +"App" }; th { +"Grants" }
                    th { +"Used" }; th { +"Created" }; th { }
                }
            }
            tbody {
                invites.forEach { invite ->
                    tr {
                        td("mono") { +invite.code }
                        td { +(invite.label ?: "—") }
                        td {
                            if (invite.audience == Audience.BUYER) {
                                +appName(invite.audience)
                            } else {
                                span("tag") { +appName(invite.audience) }
                            }
                        }
                        td {
                            if (invite.grantsTester) span("tag") { +"evaluator" }
                            if (invite.grantsShopMode) {
                                if (invite.grantsTester) +" "
                                span("tag") { +"shop tablet" }
                            }
                            if (!invite.grantsTester && !invite.grantsShopMode) +audienceNoun(invite.audience)
                        }
                        td { +invite.timesUsed.toString() }
                        td { +invite.createdAt.readable() }
                        td {
                            if (invite.revokedAt != null) {
                                span("muted") { +"revoked ${invite.revokedAt.readable()}" }
                            } else {
                                postForm("/admin/invites/${invite.code}/revoke", session, inline = true) {
                                    button(type = ButtonType.submit, classes = "quiet") { +"Revoke" }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

fun HTML.adminsPage(
    session: AdminSession,
    admins: List<AdminRow>,
    notice: String?,
    createdSecret: Enrolment?,
    devices: List<TrustedDevice>,
) = page("Admins", session, "admins") {
    subtitle("People who can read this portal.")
    if (notice != null) warning(notice)
    if (createdSecret != null) {
        div("warn") {
            p {
                strongText("Give this to them in person or over something private. ")
                +"It is shown once and cannot be recovered — if it is lost, reset their "
                +"2FA below and hand over the new one."
            }
            qrCode(createdSecret.uri)
            p("mono") { code { +createdSecret.secret } }
        }
    }
    div("card") {
        postForm("/admin/admins", session) {
            labelledField("Name", "name")
            labelledField("Email", "email", InputType.email)
            labelledField("Temporary password", "password", InputType.password)
            button(type = ButtonType.submit) { +"Add an admin" }
        }
    }
    br()
    table {
        thead {
            tr {
                th { +"Email" }; th { +"Name" }; th { +"2FA" }; th { +"Added by" }
                th { +"Last signed in" }; th { }
            }
        }
        tbody {
            admins.forEach { admin ->
                tr {
                    td {
                        +admin.email
                        if (admin.disabled) span("muted") { +" (disabled)" }
                    }
                    td { +admin.name }
                    td { +if (admin.twoFactorReady) "set up" else "not yet" }
                    td { +(admin.createdByEmail ?: "—") }
                    td { +(admin.lastSignInAt?.readable() ?: "never") }
                    td {
                        if (admin.id != session.adminId) {
                            val action = if (admin.disabled) "enable" else "disable"
                            postForm("/admin/admins/${admin.id}/$action", session, inline = true) {
                                button(type = ButtonType.submit, classes = "quiet") { +action }
                            }
                            if (!admin.disabled && admin.twoFactorReady) {
                                // Password-confirmed, because a reset is how somebody with
                                // a borrowed session would move a second factor onto their
                                // own device.
                                postForm(
                                    "/admin/admins/${admin.id}/reset-2fa",
                                    session,
                                    inline = true,
                                ) {
                                    input(type = InputType.password, name = "password") {
                                        attributes["placeholder"] = "your password"
                                    }
                                    button(type = ButtonType.submit, classes = "quiet") {
                                        +"Reset 2FA"
                                    }
                                }
                            }
                        } else span("muted") { +"you" }
                    }
                }
            }
        }
    }
    h2 { +"Remembered browsers" }
    div("card") {
        if (devices.isEmpty()) {
            p("muted") { +"None. You will be asked for a code every time you sign in." }
        } else {
            p {
                +"These browsers skip the code until they expire. Revoke them if one is on a "
                +"computer you no longer have."
            }
            table {
                thead { tr { th { +"Browser" }; th { +"Remembered" }; th { +"Last used" }; th { +"Expires" } } }
                tbody {
                    devices.forEach { device ->
                        tr {
                            td { +(device.label ?: "unknown") }
                            td { +device.createdAt.readable() }
                            td { +(device.lastUsedAt?.readable() ?: "not since") }
                            td { +device.expiresAt.readable() }
                        }
                    }
                }
            }
            postForm("/admin/devices/revoke", session) {
                button(type = ButtonType.submit, classes = "quiet") { +"Forget all of them" }
            }
        }
    }
    h2 { +"Your password" }
    div("card") {
        postForm("/admin/password", session) {
            labelledField("Current password", "current", InputType.password)
            labelledField("New password", "next", InputType.password)
            button(type = ButtonType.submit) { +"Change it" }
        }
    }
}

/**
 * What the evaluator thought, shown with the conversation rather than behind a request.
 *
 * It is one row keyed on the session, so a button that had to go and ask would sometimes
 * come back with "there isn't one" — worse than a page that already knows. The list links
 * straight to the #critique anchor for the same reason.
 */
private fun FlowContent.testerCritique(critique: TesterFeedback) {
    div("card") {
        id = "critique"
        h2 { +"The evaluator's review" }
        dl("critique") {
            dt { +"Did the assistant make mistakes?" }
            dd {
                +when (critique.mistakes) {
                    "yes" -> "Yes"
                    "no" -> "No"
                    else -> "Not sure"
                }
            }
            critique.mistakesDetail?.let {
                dt { +"What went wrong" }
                // Customer- and evaluator-typed text. kotlinx.html escapes on output, which
                // is why none of this page uses unsafe.
                dd { +it }
            }
            dt { +"Quality of the advice" }
            dd {
                // Stars and the number: a glyph count is quick to read and hard to cite.
                +"${"★".repeat(critique.adviceStars)}${"☆".repeat(5 - critique.adviceStars)}"
                span("muted") { +" ${critique.adviceStars} of 5" }
            }
            dt { +"Quality of the furniture" }
            dd {
                +"${critique.itemQuality} of 10"
                span("muted") { +" (10 = no defects)" }
            }
            critique.extraFeedback?.let {
                dt { +"Anything else" }
                dd { +it }
            }
        }
    }
}

fun HTML.apiKeysPage(
    session: AdminSession,
    keys: List<ApiKeyRow>,
    notice: String?,
    /** A key just created. Shown once, because only its hash is stored. */
    created: String?,
) = page("API keys", session, "api-keys") {
    subtitle("Keys for the read-only data API.")
    if (notice != null) warning(notice)
    if (created != null) {
        div("warn") {
            p {
                strongText("Copy this now. ")
                +"It is shown once and cannot be recovered — only its hash is stored. If it "
                +"is lost, revoke it and make another."
            }
            p("mono") { code { +created } }
            p("muted") {
                +"Send it as an Authorization: Bearer header, or as X-API-Key."
            }
        }
    }
    div("warn") {
        p {
            strongText("These read everything. ")
            +"Phone numbers, names, business locations, every conversation and every "
            +"photograph. Treat a key like the database password, not like a URL: anyone "
            +"holding it has the whole corpus without a second factor. Every request it "
            +"makes is recorded in the audit log."
        }
    }
    div("card") {
        postForm("/admin/api-keys", session) {
            labelledField("What is it for", "label")
            button(type = ButtonType.submit) { +"Create a key" }
        }
    }
    br()
    table {
        thead {
            tr {
                th { +"Key" }; th { +"For" }; th { +"Created by" }; th { +"Created" }
                th { +"Last used" }; th { }
            }
        }
        tbody {
            keys.forEach { key ->
                tr {
                    td("mono") { +"${key.prefix}…" }
                    td { +key.label }
                    td { +(key.createdByEmail ?: "—") }
                    td { +key.createdAt.readable() }
                    td {
                        // "Never" is worth seeing: a key created months ago and never used
                        // is one to revoke rather than wonder about.
                        +(key.lastUsedAt?.readable() ?: "never")
                    }
                    td {
                        if (key.revokedAt != null) {
                            span("muted") { +"revoked ${key.revokedAt.readable()}" }
                        } else {
                            postForm("/admin/api-keys/${key.id}/revoke", session, inline = true) {
                                button(type = ButtonType.submit, classes = "quiet") { +"Revoke" }
                            }
                        }
                    }
                }
            }
        }
    }
}

fun HTML.auditPage(session: AdminSession, page: Page<AuditRow>, offset: Int, limit: Int) =
    page("Audit", session, "audit") {
        subtitle("Who looked at what. This portal can read every conversation, so it keeps a record.")
        table {
            thead {
                tr { th { +"When" }; th { +"Who" }; th { +"Action" }; th { +"Target" }; th { +"Detail" }; th { +"From" } }
            }
            tbody {
                page.items.forEach { entry ->
                    tr {
                        td { +entry.createdAt.readable() }
                        td { +entry.adminEmail }
                        td { +entry.action }
                        td("mono") { +(entry.target ?: "") }
                        td { +(entry.detail ?: "") }
                        td("muted") { +(entry.ip ?: "") }
                    }
                }
            }
        }
        pager("/admin/audit", offset, limit, page.hasMore)
    }
