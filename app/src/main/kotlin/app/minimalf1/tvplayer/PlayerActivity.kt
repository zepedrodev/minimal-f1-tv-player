package app.minimalf1.tvplayer

import android.content.res.Configuration
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.window.OnBackInvokedDispatcher
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.fragment.app.FragmentActivity
import androidx.leanback.widget.VerticalGridView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class PlayerActivity : FragmentActivity() {
    private var player: ExoPlayer? = null
    private lateinit var message: TextView
    private lateinit var optionsPanel: View
    private lateinit var optionsList: VerticalGridView
    private lateinit var playerView: PlayerView
    private lateinit var exitDialog: View
    private lateinit var exitStay: View
    private lateinit var exitLeave: View
    private lateinit var qualityStore: QualityStore
    private val ui = Handler(Looper.getMainLooper())
    private var stickyMessage = false
    private var menuEntries: List<MenuEntry> = emptyList()
    private val hideMessage = Runnable {
        if (!stickyMessage) message.visibility = View.GONE
    }
    private var backHandled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        message = findViewById(R.id.player_message)
        playerView = findViewById(R.id.player_view)
        optionsPanel = findViewById(R.id.options_panel)
        optionsList = findViewById(R.id.options_list)
        exitDialog = findViewById(R.id.exit_dialog)
        exitStay = findViewById(R.id.exit_stay)
        exitLeave = findViewById(R.id.exit_leave)
        findViewById<View>(R.id.exit_card).setOnClickListener { }
        exitDialog.setOnClickListener { dismissExitDialog() }
        exitStay.setOnClickListener { dismissExitDialog() }
        exitLeave.setOnClickListener { finish() }
        ScreenLayout.sizePanel(optionsPanel)
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                if (visibility == View.VISIBLE && exitDialog.visibility == View.VISIBLE) {
                    playerView.hideController()
                }
            },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                handleBack()
            }
        }
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.setOnClickListener { openOptions() }
        qualityStore = QualityStore(this)
        if (intent.getBooleanExtra(EXTRA_CHECK, false)) {
            play(Playable(CHECK_URL, null, null))
            return
        }
        val contentId = intent.getStringExtra(EXTRA_CONTENT)
        val channelId = intent.getStringExtra(EXTRA_CHANNEL)
        val token = SessionStore(this).ascendon()
        if (contentId.isNullOrBlank() || token.isNullOrBlank()) {
            show("Sign in before playing a channel.")
            return
        }
        show("Opening one stream…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val client = F1Client(token)
                    client.prepare()
                    client.play(contentId, channelId)
                }
            }
            result.onFailure {
                if (it is SessionExpired) SessionStore(this@PlayerActivity).clear()
                show(it.message ?: "Playback failed")
            }
            result.onSuccess { play(it) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ScreenLayout.sizePanel(optionsPanel)
    }

    private fun play(item: Playable) {
        val http = DefaultHttpDataSource.Factory().setUserAgent("F1Player/1.0 (Android TV)")
        val builder = ExoPlayer.Builder(this)
        val licenseUrl = item.licenseUrl?.takeIf { F1Client.isTrustedLicenseUrl(it) }
        val drmHeaders = if (licenseUrl != null) {
            buildMap {
                item.entitlement?.let { put("entitlementtoken", it) }
                SessionStore(this@PlayerActivity).ascendon()?.let { put("ascendontoken", it) }
            }
        } else {
            emptyMap()
        }
        if (licenseUrl != null) {
            val callback = HttpMediaDrmCallback(licenseUrl, http)
            drmHeaders.forEach { (key, value) -> callback.setKeyRequestProperty(key, value) }
            val drm = DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(callback)
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(this).setDrmSessionManagerProvider { drm })
        }
        val exo = builder.build()
        player = exo
        playerView.player = exo
        playerView.requestFocus()
        val media = MediaItem.Builder().setUri(item.url).apply {
            if (licenseUrl != null) {
                setDrmConfiguration(
                    MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                        .setLicenseUri(licenseUrl)
                        .setLicenseRequestHeaders(drmHeaders)
                        .build(),
                )
            }
        }.build()
        exo.setMediaItem(media)
        applyQuality(exo, qualityStore.get())
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                show(error.errorCodeName + ": " + (error.message ?: "playback error"), sticky = true)
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (optionsPanel.visibility == View.VISIBLE) refreshMenuLabels()
            }
        })
        exo.prepare()
        exo.playWhenReady = true
        clearMessage()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isBackKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) handleBack()
            return true
        }
        if (exitDialog.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        val menuOpen = optionsPanel.visibility == View.VISIBLE
        if (isOptionsKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (menuOpen) closeOptions() else openOptions()
            }
            return true
        }
        if (!menuOpen) return super.dispatchKeyEvent(event)
        if (isMenuCenterKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) activateMenu()
            return true
        }
        val section = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            KeyEvent.KEYCODE_DPAD_LEFT -> -1
            else -> 0
        }
        if (section != 0) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) moveMenuSection(section > 0)
            return true
        }
        val step = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 1
            else -> 0
        }
        if (step != 0 && menuOpen && menuEntries.isNotEmpty()) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val next = (optionsList.selectedPosition + step).coerceIn(0, menuEntries.lastIndex)
                optionsList.selectedPosition = next
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleBack() {
        if (backHandled) return
        backHandled = true
        when {
            exitDialog.visibility == View.VISIBLE -> dismissExitDialog()
            optionsPanel.visibility == View.VISIBLE -> closeOptions()
            transportVisible() -> playerView.hideController()
            else -> showExitDialog()
        }
        window.decorView.post { backHandled = false }
    }

    private fun showExitDialog() {
        playerView.hideController()
        exitDialog.visibility = View.VISIBLE
        exitStay.post { exitStay.requestFocus() }
    }

    private fun dismissExitDialog() {
        if (exitDialog.visibility != View.VISIBLE) return
        exitDialog.visibility = View.GONE
        playerView.requestFocus()
    }

    private fun transportVisible(): Boolean {
        if (playerView.isControllerFullyVisible) return true
        val controller = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_controller) ?: return false
        return controller.visibility == View.VISIBLE && controller.alpha > 0f
    }

    private fun isBackKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE

    private fun openOptions() {
        val exo = player ?: return
        menuEntries = buildMenu(exo)
        optionsList.adapter = MenuAdapter(menuEntries) { index ->
            optionsList.selectedPosition = index
            activateMenu()
        }
        val selected = menuEntries.indexOfFirst { it.quality == qualityStore.get() }.coerceAtLeast(0)
        optionsList.selectedPosition = selected
        optionsPanel.visibility = View.VISIBLE
        playerView.hideController()
        optionsList.requestFocus()
    }

    private fun closeOptions() {
        optionsPanel.visibility = View.GONE
        menuEntries = emptyList()
        playerView.hideController()
        playerView.requestFocus()
    }

    private fun activateMenu() {
        val exo = player ?: return
        val entry = menuEntries.getOrNull(optionsList.selectedPosition) ?: return
        when (entry.kind) {
            MenuKind.QUALITY -> entry.quality?.let { select(it) }
            MenuKind.AUDIO -> selectAudio(exo, entry)
            MenuKind.CAPTION -> selectCaption(exo, entry)
        }
    }

    private fun moveMenuSection(toAudio: Boolean) {
        val target = if (toAudio) {
            menuEntries.indexOfFirst { it.kind == MenuKind.AUDIO || it.kind == MenuKind.CAPTION }
        } else {
            menuEntries.indexOfFirst { it.quality == qualityStore.get() }.let { found ->
                if (found >= 0) found else menuEntries.indexOfFirst { it.kind == MenuKind.QUALITY }
            }
        }
        if (target >= 0) optionsList.selectedPosition = target
    }

    private fun select(quality: Quality) {
        qualityStore.set(quality)
        player?.let { applyQuality(it, quality) }
        refreshMenuLabels()
    }

    private fun selectAudio(exo: ExoPlayer, entry: MenuEntry) {
        val group = entry.group ?: return
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, entry.trackIndex))
            .build()
        refreshMenuLabels()
    }

    private fun selectCaption(exo: ExoPlayer, entry: MenuEntry) {
        val builder = exo.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
        val group = entry.group
        if (group == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, entry.trackIndex))
        }
        exo.trackSelectionParameters = builder.build()
        refreshMenuLabels()
    }

    private fun refreshMenuLabels() {
        val exo = player ?: return
        if (optionsPanel.visibility != View.VISIBLE) return
        val position = optionsList.selectedPosition
        menuEntries = buildMenu(exo)
        optionsList.adapter = MenuAdapter(menuEntries) { index ->
            optionsList.selectedPosition = index
            activateMenu()
        }
        optionsList.selectedPosition = position.coerceAtMost(menuEntries.lastIndex)
    }

    private fun buildMenu(exo: ExoPlayer): List<MenuEntry> {
        val selected = qualityStore.get()
        val rows = mutableListOf(
            MenuEntry(mark(selected == Quality.AUTO) + "Auto", MenuKind.QUALITY, Quality.AUTO),
            MenuEntry(mark(selected == Quality.P720) + "720p", MenuKind.QUALITY, Quality.P720),
            MenuEntry(mark(selected == Quality.P1080) + "1080p", MenuKind.QUALITY, Quality.P1080),
        )
        trackRows(exo, C.TRACK_TYPE_AUDIO, MenuKind.AUDIO).forEach { rows += it }
        val captionsOff = exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        rows += MenuEntry(mark(captionsOff) + "Captions off", MenuKind.CAPTION)
        trackRows(exo, C.TRACK_TYPE_TEXT, MenuKind.CAPTION).forEach { rows += it }
        return disambiguate(rows)
    }

    private fun disambiguate(rows: List<MenuEntry>): List<MenuEntry> {
        val bare = rows.map { it.title.removePrefix("● ") }
        val counts = bare.groupingBy { it }.eachCount()
        val seen = mutableMapOf<String, Int>()
        return rows.mapIndexed { index, entry ->
            val name = bare[index]
            if ((counts[name] ?: 0) < 2) {
                entry
            } else {
                val number = (seen[name] ?: 0) + 1
                seen[name] = number
                val mark = if (entry.title.startsWith("● ")) "● " else ""
                entry.copy(title = mark + name + " " + number)
            }
        }
    }

    private fun trackRows(exo: ExoPlayer, type: Int, kind: MenuKind): List<MenuEntry> {
        return exo.currentTracks.groups.filter { it.type == type }.flatMap { group ->
            (0 until group.length).mapNotNull { index ->
                if (!group.isTrackSupported(index)) return@mapNotNull null
                val format = group.getTrackFormat(index)
                val name = format.label?.takeIf { it.isNotBlank() }
                    ?: format.language?.takeIf { it.isNotBlank() }
                    ?: "Track ${index + 1}"
                val prefix = if (kind == MenuKind.AUDIO) "Audio · " else "Captions · "
                val captionsOn = !exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
                val selected = group.isTrackSelected(index) && (kind != MenuKind.CAPTION || captionsOn)
                MenuEntry(mark(selected) + prefix + name, kind, group = group, trackIndex = index)
            }
        }
    }

    private fun applyQuality(exo: ExoPlayer, quality: Quality) {
        val (screenWidth, screenHeight) = nativeVideoSize()
        val (chosenWidth, chosenHeight) = when (quality) {
            Quality.P720 -> 1280 to 720
            Quality.P1080 -> 1920 to 1080
            Quality.AUTO -> screenWidth to screenHeight
        }
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(minOf(chosenWidth, screenWidth), minOf(chosenHeight, screenHeight))
            .build()
    }

    @Suppress("DEPRECATION")
    private fun nativeVideoSize(): Pair<Int, Int> {
        val point = Point()
        windowManager.defaultDisplay.getRealSize(point)
        return maxOf(point.x, point.y).coerceAtLeast(1) to minOf(point.x, point.y).coerceAtLeast(1)
    }

    private fun show(text: String, sticky: Boolean = false) {
        stickyMessage = sticky
        message.text = text
        message.visibility = View.VISIBLE
        ui.removeCallbacks(hideMessage)
        if (!sticky) ui.postDelayed(hideMessage, 4_000)
    }

    private fun clearMessage() {
        stickyMessage = false
        ui.removeCallbacks(hideMessage)
        message.text = ""
        message.visibility = View.GONE
    }

    private fun isOptionsKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_MENU ||
            keyCode == KeyEvent.KEYCODE_SETTINGS ||
            keyCode == KeyEvent.KEYCODE_TV_CONTENTS_MENU ||
            keyCode == KeyEvent.KEYCODE_INFO

    private fun isMenuCenterKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == KeyEvent.KEYCODE_BUTTON_A ||
            keyCode == KeyEvent.KEYCODE_BUTTON_SELECT

    private fun mark(on: Boolean): String = if (on) "● " else ""

    override fun onStop() {
        player?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        ui.removeCallbacks(hideMessage)
        playerView.player = null
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CHECK = "player_check"
        const val EXTRA_CONTENT = "content_id"
        const val EXTRA_CHANNEL = "channel_id"
        private const val CHECK_URL =
            "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8"
    }
}

private enum class MenuKind { QUALITY, AUDIO, CAPTION }

private data class MenuEntry(
    val title: String,
    val kind: MenuKind,
    val quality: Quality? = null,
    val group: Tracks.Group? = null,
    val trackIndex: Int = 0,
)

private class MenuAdapter(
    private val entries: List<MenuEntry>,
    private val onClick: (Int) -> Unit,
) : androidx.recyclerview.widget.RecyclerView.Adapter<MenuAdapter.Holder>() {
    class Holder(view: TextView) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view) {
        val label: TextView = view
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false) as TextView
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.label.text = entries[position].title
        holder.label.setOnClickListener {
            val index = holder.bindingAdapterPosition
            if (index != androidx.recyclerview.widget.RecyclerView.NO_POSITION) onClick(index)
        }
    }

    override fun getItemCount(): Int = entries.size
}
