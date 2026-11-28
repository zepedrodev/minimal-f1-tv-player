package app.minimalf1.tvplayer

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.window.OnBackInvokedDispatcher
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.leanback.widget.VerticalGridView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.Year
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

class BrowseActivity : FragmentActivity() {
    private lateinit var title: TextView
    private lateinit var message: TextView
    private lateinit var list: VerticalGridView
    private lateinit var filterChip: View
    private lateinit var filterLabel: TextView
    private lateinit var filterPanel: View
    private lateinit var filterTitle: TextView
    private lateinit var filterList: VerticalGridView
    private var filterRows: List<CatalogRow> = emptyList()
    private val stack = ArrayDeque<Screen>()
    private var homeGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        title = findViewById(R.id.title)
        message = findViewById(R.id.message)
        list = findViewById(R.id.list)
        filterChip = findViewById(R.id.filter_chip)
        filterLabel = findViewById(R.id.filter_label)
        filterPanel = findViewById(R.id.filter_panel)
        filterTitle = findViewById(R.id.panel_title)
        filterList = findViewById(R.id.filter_list)
        filterChip.setOnClickListener { openFilter() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                if (!goBack()) finish()
            }
        }
        findViewById<View>(R.id.root)?.let { ScreenLayout.applySystemBars(it) }
        ScreenLayout.sizePanel(filterPanel)
        showRoot(loadWeekends = false)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ScreenLayout.sizePanel(filterPanel)
    }

    override fun onResume() {
        super.onResume()
        if (stack.size <= 1) showRoot(loadWeekends = true)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val filterOpen = filterPanel.visibility == View.VISIBLE
        if (isOptionsKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (filterOpen) closeFilter() else openFilter()
            }
            return true
        }
        if (filterOpen) {
            if (isCenterKey(event.keyCode)) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    filterRows.getOrNull(filterList.selectedPosition)?.let { onRow(it) }
                }
                return true
            }
            val step = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> -1
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                else -> 0
            }
            if (step != 0 && filterRows.isNotEmpty()) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    filterList.selectedPosition = (filterList.selectedPosition + step).coerceIn(0, filterRows.lastIndex)
                }
                return true
            }
            return true
        }
        if (filterChip.visibility == View.VISIBLE && !filterChip.hasFocus() &&
            event.keyCode == KeyEvent.KEYCODE_DPAD_UP && list.hasFocus() && atListTop()
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) filterChip.requestFocus()
            return true
        }
        if (filterChip.visibility == View.VISIBLE && filterChip.hasFocus()) {
            if (isCenterKey(event.keyCode)) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) openFilter()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) focusListTop()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
            ) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0 && goBack()
        ) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun goBack(): Boolean {
        if (filterPanel.visibility == View.VISIBLE) {
            closeFilter()
            return true
        }
        if (stack.size > 1) {
            stack.removeLast()
            val returned = collapseUpcoming(stack.removeLast())
            stack.addLast(returned)
            render(returned)
            return true
        }
        return false
    }

    private fun showRoot(loadWeekends: Boolean) {
        val generation = ++homeGeneration
        stack.clear()
        filterPanel.visibility = View.GONE
        val store = SessionStore(this)
        store.adoptCookieSession()
        val signedIn = store.ascendon() != null
        val rows = if (signedIn) seasonRows() else listOf(
            CatalogRow(getString(R.string.sign_in), "signin", CatalogRow.Kind.SEASON),
            CatalogRow(getString(R.string.player_check), "check", CatalogRow.Kind.SEASON),
        )
        stack.addLast(Screen(getString(R.string.app_name), rows, null))
        render(stack.last(), firstSelectable(rows))
        val token = store.ascendon()
        if (!signedIn || !loadWeekends || token == null) return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { homeWeekends(token) }
            }
            if (generation != homeGeneration || stack.size != 1) return@launch
            result.onFailure { error ->
                if (error is SessionExpired) {
                    SessionStore(this@BrowseActivity).clear()
                    showRoot(loadWeekends = false)
                    message.visibility = View.VISIBLE
                    message.text = error.message
                }
            }
            result.onSuccess { weekends ->
                if (generation != homeGeneration || stack.size != 1) return@onSuccess
                val current = stack.last().rows
                val first = firstSelectable(current)
                val stayed = list.selectedPosition > first
                val selectedId = current.getOrNull(list.selectedPosition)?.id
                val home = homeRows(weekends)
                val focus = if (!stayed) {
                    firstSelectable(home)
                } else {
                    home.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: firstSelectable(home)
                }
                stack.clear()
                stack.addLast(Screen(getString(R.string.app_name), home, null))
                render(stack.last(), focus)
            }
        }
    }

    private fun seasonRows(): List<CatalogRow> = listOf(
        CatalogRow("Available Seasons", "seasons", CatalogRow.Kind.SEPARATOR),
        CatalogRow("2026", "2026", CatalogRow.Kind.SEASON),
        CatalogRow("2025", "2025", CatalogRow.Kind.SEASON),
        CatalogRow("2024", "2024", CatalogRow.Kind.SEASON),
        CatalogRow("Account", "account", CatalogRow.Kind.SEPARATOR),
        CatalogRow("Sign out", "signout", CatalogRow.Kind.SEASON),
    )

    private fun homeRows(weekends: HomeWeekends): List<CatalogRow> = buildList {
        val summary = seriesSummary(weekends.live)
        weekends.live.forEach { session ->
            add(session.copy(label = sessionLabel(session)))
        }
        weekends.current?.let {
            add(CatalogRow("Current Weekend", "current-weekend", CatalogRow.Kind.SEPARATOR))
            add(it)
        }
        weekends.previous?.let {
            add(CatalogRow("Previous Weekend", "previous-weekend", CatalogRow.Kind.SEPARATOR))
            add(it)
        }
        weekends.next?.let {
            add(CatalogRow("Next Weekend", "next-weekend", CatalogRow.Kind.SEPARATOR))
            add(it)
        }
        addAll(seasonRows().map { season ->
            if (weekends.liveYear != null && season.id == weekends.liveYear) {
                season.copy(airing = true, series = summary)
            } else {
                season
            }
        })
    }

    private fun firstSelectable(rows: List<CatalogRow>): Int =
        rows.indexOfFirst { it.kind != CatalogRow.Kind.SEPARATOR }.coerceAtLeast(0)

    private fun homeWeekends(token: String): HomeWeekends {
        val client = F1Client(token)
        client.prepare()
        val year = Year.now().value
        val now = System.currentTimeMillis()
        val meetings = client.meetings(year.toString())
        var current = currentWeekend(meetings, now)
        var currentYear = if (current == null) null else year.toString()
        var previous = latestPast(meetings, now)
        var next = earliestFuture(meetings, now)
        if (current == null || previous == null) {
            val priorYear = (year - 1).toString()
            val prior = client.meetings(priorYear)
            if (current == null) {
                current = currentWeekend(prior, now)
                if (current != null) currentYear = priorYear
            }
            if (previous == null) previous = latestPast(prior, now)
        }
        if (current == null || next == null) {
            val followingYear = (year + 1).toString()
            val following = client.meetings(followingYear)
            if (current == null) {
                current = currentWeekend(following, now)
                if (current != null) currentYear = followingYear
            }
            if (next == null) next = earliestFuture(following, now)
        }
        val meeting = current
        val live = if (meeting == null) {
            emptyList()
        } else {
            orderLive(
                runCatching { client.sessions(meeting.id).filter { it.onAir(now) } }
                    .getOrDefault(emptyList())
                    .distinctBy { it.id },
            )
        }
        val summary = seriesSummary(live)
        return HomeWeekends(
            current = if (live.isNotEmpty() && meeting != null) meeting.copy(airing = true, series = summary) else meeting,
            previous = previous,
            next = next,
            liveYear = if (live.isNotEmpty()) currentYear else null,
            live = live,
        )
    }

    private fun orderLive(sessions: List<CatalogRow>): List<CatalogRow> =
        sessions.sortedWith(
            compareBy<CatalogRow> { seriesRank(it.series) }
                .thenBy { if (it.startMs > 0L) it.startMs else Long.MAX_VALUE }
                .thenBy { it.title },
        )

    private fun seriesRank(name: String?): Int {
        val index = SERIES_RANK.indexOf(name)
        return if (index < 0) SERIES_RANK.size else index
    }

    private fun seriesSummary(sessions: List<CatalogRow>): String? =
        sessions.mapNotNull { row -> row.series?.takeIf { it.isNotBlank() && it != "Other" } }
            .distinct()
            .sortedWith(seriesOrder)
            .joinToString(" · ")
            .ifBlank { null }

    private fun withLiveMeetings(client: F1Client, meetings: List<CatalogRow>): List<CatalogRow> {
        val now = System.currentTimeMillis()
        return meetings.map { meeting ->
            val underway = meeting.startMs in 1..now && finishOf(meeting) >= now
            if (!underway) meeting
            else {
                val live = runCatching { client.sessions(meeting.id).filter { it.onAir(now) } }.getOrDefault(emptyList())
                if (live.isEmpty()) meeting else meeting.copy(airing = true, series = seriesSummary(live))
            }
        }
    }

    private fun currentWeekend(meetings: List<CatalogRow>, now: Long): CatalogRow? =
        meetings.filter { it.startMs in 1..now && finishOf(it) >= now }.maxByOrNull { it.startMs }

    private fun latestPast(meetings: List<CatalogRow>, now: Long): CatalogRow? =
        meetings.filter { it.startMs > 0 && finishOf(it) < now }.maxByOrNull { it.startMs }

    private fun earliestFuture(meetings: List<CatalogRow>, now: Long): CatalogRow? =
        meetings.filter { it.startMs > now }.minByOrNull { it.startMs }

    private fun render(screen: Screen, focus: Int = 0) {
        title.text = screen.title
        message.visibility = if (screen.note == null) View.GONE else View.VISIBLE
        message.text = screen.note
        updateFilterChip(screen)
        list.adapter = RowAdapter(screen.rows) { row -> onRow(row) }
        val position = if (screen.sessions != null) firstSelectable(screen.rows) else focus.coerceAtLeast(0)
        list.selectedPosition = position
        if (screen.sessions != null && screen.rows.isEmpty()) filterChip.requestFocus() else list.requestFocus()
    }

    private fun updateFilterChip(screen: Screen) {
        val onSessions = screen.sessions != null
        filterChip.visibility = if (onSessions) View.VISIBLE else View.GONE
        if (!onSessions) return
        val name = screen.series ?: "All series"
        filterLabel.text = name
        filterChip.contentDescription = "$name, menu"
    }

    private fun atListTop(): Boolean {
        val rows = stack.lastOrNull()?.rows ?: return false
        return list.selectedPosition <= firstSelectable(rows)
    }

    private fun focusListTop() {
        val rows = stack.lastOrNull()?.rows ?: return
        if (rows.isEmpty()) return
        list.selectedPosition = firstSelectable(rows)
        list.requestFocus()
    }

    private fun onRow(row: CatalogRow) {
        if (!row.watchable()) return
        when (row.kind) {
            CatalogRow.Kind.SEPARATOR -> return
            CatalogRow.Kind.MORE -> {
                showMoreUpcoming()
                return
            }
            CatalogRow.Kind.FILTER -> {
                applySeries(row.id.takeIf { it != "all" })
                return
            }
            else -> Unit
        }
        when (row.id) {
            "signin" -> startActivity(Intent(this, SignInActivity::class.java))
            "signout" -> {
                SessionStore(this).clear()
                showRoot(loadWeekends = false)
            }
            "check" -> startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_CHECK, true))
            else -> if (row.kind == CatalogRow.Kind.CHANNEL) play(row) else open(row)
        }
    }

    private fun open(row: CatalogRow) {
        val token = SessionStore(this).ascendon() ?: return
        message.visibility = View.VISIBLE
        message.text = "Loading…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val client = F1Client(token)
                    client.prepare()
                    when (row.kind) {
                        CatalogRow.Kind.LIVE -> client.liveNow()
                        CatalogRow.Kind.SEASON -> withLiveMeetings(client, client.meetings(row.id))
                        CatalogRow.Kind.EVENT -> client.sessions(row.id)
                        CatalogRow.Kind.SESSION -> client.channels(row.id).map { channel ->
                            channel.copy(
                                startMs = row.startMs,
                                endMs = row.endMs,
                                series = row.series,
                                airing = row.airing,
                                replay = row.replay,
                                withheld = row.withheld,
                            )
                        }
                        CatalogRow.Kind.CHANNEL,
                        CatalogRow.Kind.SEPARATOR,
                        CatalogRow.Kind.MORE,
                        CatalogRow.Kind.FILTER,
                        -> emptyList()
                    }
                }
            }
            result.onFailure { error ->
                if (error is SessionExpired) {
                    SessionStore(this@BrowseActivity).clear()
                    showRoot(loadWeekends = false)
                    message.visibility = View.VISIBLE
                    message.text = error.message
                    return@onFailure
                }
                message.visibility = View.VISIBLE
                message.text = error.message ?: "Could not load the catalogue"
            }
            result.onSuccess { rows ->
                if (row.kind == CatalogRow.Kind.CHANNEL || (row.kind == CatalogRow.Kind.SESSION && rows.size == 1 && rows[0].kind == CatalogRow.Kind.CHANNEL)) {
                    play(rows.first())
                    return@onSuccess
                }
                if (rows.isEmpty()) {
                    message.visibility = View.VISIBLE
                    message.text = "Nothing in this list."
                    return@onSuccess
                }
                val meetings = if (row.kind == CatalogRow.Kind.SEASON) rows else null
                val sessions = if (row.kind == CatalogRow.Kind.EVENT) rows else null
                val shown = when (row.kind) {
                    CatalogRow.Kind.SEASON -> arrangeMeetings(rows, expanded = false)
                    CatalogRow.Kind.EVENT -> arrangeSessions(rows, null)
                    else -> rows
                }
                val note = if (row.kind == CatalogRow.Kind.EVENT && shown.isEmpty()) "No sessions." else null
                stack.addLast(Screen(row.title, shown, note, meetings, sessions = sessions, series = null))
                render(stack.last())
            }
        }
    }

    private fun showMoreUpcoming() {
        val screen = stack.lastOrNull() ?: return
        val meetings = screen.meetings ?: return
        val focus = screen.rows.indexOfFirst { it.kind == CatalogRow.Kind.MORE }
        stack.removeLast()
        stack.addLast(screen.copy(rows = arrangeMeetings(meetings, expanded = true), upcomingExpanded = true))
        render(stack.last(), focus)
    }

    private fun collapseUpcoming(screen: Screen): Screen {
        val meetings = screen.meetings ?: return screen
        if (!screen.upcomingExpanded) return screen
        return screen.copy(rows = arrangeMeetings(meetings, expanded = false), upcomingExpanded = false)
    }

    private fun arrangeMeetings(meetings: List<CatalogRow>, expanded: Boolean): List<CatalogRow> {
        val now = System.currentTimeMillis()
        val dated = meetings.filter { it.startMs > 0 }.distinctBy { it.id }
        if (dated.isEmpty()) return meetings
        val upcoming = dated.filter { finishOf(it) >= now }.sortedBy { it.startMs }
        val past = dated.filter { finishOf(it) < now }.sortedByDescending { it.startMs } +
            meetings.filter { it.startMs <= 0 }
        val shownUpcoming = if (expanded) upcoming else upcoming.take(UPCOMING_LIMIT)
        return buildList {
            addAll(shownUpcoming)
            if (!expanded && upcoming.size > UPCOMING_LIMIT) {
                add(CatalogRow("Show more", "show-more", CatalogRow.Kind.MORE))
            }
            if (past.isNotEmpty()) {
                add(CatalogRow("Past weekends", "separator", CatalogRow.Kind.SEPARATOR))
                addAll(past)
            }
        }
    }

    private fun finishOf(meeting: CatalogRow): Long = maxOf(meeting.endMs, meeting.startMs)

    private fun openFilter() {
        filterTitle.text = "Series"
        val screen = stack.lastOrNull() ?: return
        val sessions = screen.sessions ?: return
        val names = sessions.mapNotNull { it.series }.distinct().sortedWith(seriesOrder)
        filterRows = buildList {
            add(CatalogRow(mark(screen.series == null) + "All series", "all", CatalogRow.Kind.FILTER))
            names.forEach { name ->
                add(CatalogRow(mark(screen.series == name) + name, name, CatalogRow.Kind.FILTER))
            }
        }
        filterList.adapter = RowAdapter(filterRows, onClick = { onRow(it) })
        val selected = filterRows.indexOfFirst { it.id == (screen.series ?: "all") }.coerceAtLeast(0)
        filterPanel.visibility = View.VISIBLE
        filterList.selectedPosition = selected
        filterList.requestFocus()
    }

    private fun closeFilter() {
        filterPanel.visibility = View.GONE
        filterRows = emptyList()
        filterTitle.text = "Series"
        list.requestFocus()
    }

    private fun applySeries(series: String?) {
        val screen = stack.lastOrNull() ?: return
        val sessions = screen.sessions ?: return
        val shown = arrangeSessions(sessions, series)
        val note = if (shown.isEmpty()) "No ${series ?: "matching"} sessions." else null
        stack.removeLast()
        stack.addLast(screen.copy(rows = shown, note = note, series = series))
        closeFilter()
        render(stack.last())
    }

    private fun arrangeSessions(sessions: List<CatalogRow>, series: String?): List<CatalogRow> {
        val filtered = if (series == null) sessions else sessions.filter { it.series == series }
        val timed = filtered.filter { it.startMs > 0L }.sortedBy { it.startMs }
        val untimed = filtered.filter { it.startMs <= 0L }
        val grouped = timed.groupBy { dayKey(it) }
        return buildList {
            for ((_, rows) in grouped) {
                add(CatalogRow(dayLabel(rows.first()), "day-${rows.first().startMs}", CatalogRow.Kind.SEPARATOR))
                addAll(rows.map { it.copy(title = sessionLabel(it)) })
            }
            addAll(untimed)
        }
    }

    private fun dayKey(row: CatalogRow): String {
        val zoned = Instant.ofEpochMilli(row.startMs).atZone(zoneOf(row))
        return zoned.toLocalDate().toString() + "@" + zoned.zone.id
    }

    private fun dayLabel(row: CatalogRow): String {
        val zoned = Instant.ofEpochMilli(row.startMs).atZone(zoneOf(row))
        return zoned.format(DateTimeFormatter.ofPattern("EEEE d MMM", Locale.getDefault()))
    }

    private fun sessionLabel(row: CatalogRow): String {
        val name = row.title
        if (row.startMs <= 0L) return name
        val local = Instant.ofEpochMilli(row.startMs).atZone(ZoneId.systemDefault())
        val trackZone = row.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: return "$name\n${clock(local, withDay = false)}"
        val track = Instant.ofEpochMilli(row.startMs).atZone(trackZone)
        val differentDay = local.toLocalDate() != track.toLocalDate()
        val here = clock(local, differentDay)
        val there = clock(track, differentDay)
        if (here == there) return "$name\n$here"
        return "$name\n$here   ·   $there"
    }

    private fun clock(zoned: java.time.ZonedDateTime, withDay: Boolean): String {
        val pattern = if (withDay) "EEE HH:mm" else "HH:mm"
        val time = zoned.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
        return "$time ${shortZone(zoned)}"
    }

    private fun shortZone(zoned: java.time.ZonedDateTime): String {
        val name = zoned.zone.getDisplayName(TextStyle.SHORT, Locale.UK)
        if (!name.contains("/")) return name
        val seconds = zoned.offset.totalSeconds
        val sign = if (seconds < 0) "-" else "+"
        val absolute = kotlin.math.abs(seconds)
        val hours = absolute / 3600
        val minutes = (absolute % 3600) / 60
        return if (minutes == 0) "GMT$sign$hours" else "GMT$sign$hours:${minutes.toString().padStart(2, '0')}"
    }

    private fun zoneOf(row: CatalogRow): ZoneId =
        row.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

    private fun mark(on: Boolean): String = if (on) "● " else ""

    private fun isOptionsKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_MENU ||
            keyCode == KeyEvent.KEYCODE_SETTINGS ||
            keyCode == KeyEvent.KEYCODE_TV_CONTENTS_MENU ||
            keyCode == KeyEvent.KEYCODE_INFO

    private fun isCenterKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == KeyEvent.KEYCODE_BUTTON_A ||
            keyCode == KeyEvent.KEYCODE_BUTTON_SELECT

    private fun play(row: CatalogRow) {
        val parts = row.id.split("|")
        val contentId = parts[0]
        val channelId = parts.getOrNull(1)
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_CONTENT, contentId)
                .putExtra(PlayerActivity.EXTRA_CHANNEL, channelId),
        )
    }

    private data class HomeWeekends(
        val current: CatalogRow?,
        val previous: CatalogRow?,
        val next: CatalogRow?,
        val liveYear: String? = null,
        val live: List<CatalogRow> = emptyList(),
    )

    private data class Screen(
        val title: String,
        val rows: List<CatalogRow>,
        val note: String?,
        val meetings: List<CatalogRow>? = null,
        val upcomingExpanded: Boolean = false,
        val sessions: List<CatalogRow>? = null,
        val series: String? = null,
    )

    companion object {
        private const val UPCOMING_LIMIT = 3
        private val SERIES_RANK = listOf("F1", "F2", "F3", "F1 Academy", "Porsche")
        private val seriesOrder = Comparator<String> { left, right ->
            val rank = SERIES_RANK.indexOf(left).let { if (it < 0) SERIES_RANK.size else it } -
                SERIES_RANK.indexOf(right).let { if (it < 0) SERIES_RANK.size else it }
            if (rank != 0) rank else left.compareTo(right)
        }
    }
}

private fun marked(row: CatalogRow): CharSequence {
    val body = withoutSeriesPrefix(row.label ?: row.title, row.series)
    val badge = when {
        row.onAir() -> liveBadge(row.series)
        else -> seriesBadge(row)
    } ?: return body
    val text = SpannableString("$badge   $body")
    text.setSpan(ForegroundColorSpan(badgeColor(row)), 0, badge.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    text.setSpan(StyleSpan(Typeface.BOLD), 0, badge.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return text
}

private fun seriesBadge(row: CatalogRow): String? {
    if (row.kind != CatalogRow.Kind.SESSION) return null
    return row.series?.takeIf { it.isNotBlank() && it != "Other" && " · " !in it }
}

private fun badgeColor(row: CatalogRow): Int {
    if (row.onAir()) return 0xFFFF3B30.toInt()
    return when (row.series) {
        "F1" -> 0xFFFF5A52.toInt()
        "F2" -> 0xFF7EB6FF.toInt()
        "F3" -> 0xFF7DDFB0.toInt()
        "F1 Academy" -> 0xFFFF8DC6.toInt()
        "Porsche" -> 0xFFFFD27A.toInt()
        else -> 0xFFC8C8C8.toInt()
    }
}

private fun liveBadge(series: String?): String {
    val name = series?.takeIf { it.isNotBlank() && it != "Other" } ?: return "LIVE"
    return "LIVE $name"
}

private fun withoutSeriesPrefix(body: String, series: String?): String {
    if (series.isNullOrBlank() || series == "Other" || " · " in series) return body
    val trimmed = body.trimStart()
    if (!trimmed.regionMatches(0, series, 0, series.length, ignoreCase = true)) return body
    val rest = trimmed.substring(series.length)
    if (rest.firstOrNull()?.isWhitespace() != true) return body
    return rest.trimStart().ifBlank { body }
}

private class RowAdapter(
    private val rows: List<CatalogRow>,
    private val onClick: (CatalogRow) -> Unit,
) : RecyclerView.Adapter<RowAdapter.Holder>() {
    class Holder(view: TextView) : RecyclerView.ViewHolder(view) {
        val label: TextView = view
    }

    override fun getItemViewType(position: Int): Int =
        if (rows[position].kind == CatalogRow.Kind.SEPARATOR) SEPARATOR else ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val layout = if (viewType == SEPARATOR) R.layout.item_separator else R.layout.item_row
        val view = LayoutInflater.from(parent.context).inflate(layout, parent, false) as TextView
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        holder.label.text = marked(row)
        val open = row.kind != CatalogRow.Kind.SEPARATOR && row.watchable()
        if (row.kind != CatalogRow.Kind.SEPARATOR) {
            holder.label.setBackgroundResource(
                if (row.watchable()) R.drawable.row_background else R.drawable.row_background_unavailable,
            )
            holder.label.setTextColor(if (row.watchable()) 0xFFFFFFFF.toInt() else 0xFF8A8A8A.toInt())
            holder.label.isClickable = open
        }
        if (open) {
            holder.label.setOnClickListener { onClick(row) }
            holder.label.setOnKeyListener(null)
        } else {
            holder.label.setOnClickListener(null)
            holder.label.setOnKeyListener { _, keyCode, event ->
                event.action == KeyEvent.ACTION_DOWN && isActivateKey(keyCode)
            }
        }
    }

    override fun getItemCount(): Int = rows.size

    companion object {
        private const val ROW = 0
        private const val SEPARATOR = 1

        private fun isActivateKey(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
                keyCode == KeyEvent.KEYCODE_BUTTON_A ||
                keyCode == KeyEvent.KEYCODE_BUTTON_SELECT
    }
}
