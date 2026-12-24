package com.chiragshety.livetv

import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.chiragshety.livetv.databinding.ActivityMainBinding
import com.chiragshety.livetv.databinding.LaunchSplashBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@androidx.annotation.OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val updater by lazy { AppUpdater(this, scope) }
    private val adapter = ChannelAdapter()
    private var channels: List<Channel> = emptyList()
    private var filterJob: Job? = null
    private var loading = false
    private var selected: Channel? = null
    private var player: ExoPlayer? = null
    private var streamIndex = 0
    private var attempt = 0
    private var bufferTimeout: Job? = null
    private var playOnReturn = false
    private var fullScreen = false
    private val exitFullScreen = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = setFullScreen(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ui.headerPortrait.clipToOutline = true
        if (savedInstanceState == null) showSplash()
        updater.start()
        onBackPressedDispatcher.addCallback(this, exitFullScreen)
        ui.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> sizePlayer() }
        ui.video.setFullscreenButtonClickListener { setFullScreen(!fullScreen) }
        ui.exitFullScreen.setOnClickListener { setFullScreen(false) }
        ui.list.adapter = adapter
        ui.list.setOnItemClickListener { _, _, position, _ ->
            hideKeyboard()
            select(adapter.getItem(position))
            if (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK ==
                Configuration.UI_MODE_TYPE_TELEVISION) setFullScreen(true)
        }
        ui.clear.setOnClickListener { ui.search.text.clear() }
        ui.search.doAfterTextChanged {
            ui.clear.isVisible = !it.isNullOrEmpty()
            if (!loading && channels.isNotEmpty()) filter()
        }
        ui.search.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else false
        }
        ui.reload.setOnClickListener { fetch() }
        ui.retryList.setOnClickListener { fetch() }
        ui.retryStream.setOnClickListener { selected?.let { select(it) } }
        fetch(savedInstanceState?.getString("channel"), savedInstanceState?.getBoolean("playing") == true)
    }

    private fun showSplash() {
        val content = findViewById<ViewGroup>(android.R.id.content)
        val splash = LaunchSplashBinding.inflate(layoutInflater, content, false)
        splash.portrait.clipToOutline = true
        ui.root.isInvisible = true
        content.addView(splash.root)
        // Load channels behind the splash and start the timer at the first rendered frame.
        splash.root.doOnPreDraw {
            scope.launch {
                delay(1_800)
                ui.root.isVisible = true
                splash.root.animate().alpha(0f).setDuration(200)
                    .withEndAction { content.removeView(splash.root) }.start()
            }
        }
    }

    private fun hideKeyboard() {
        ui.search.clearFocus()
        WindowCompat.getInsetsController(window, ui.root).hide(WindowInsetsCompat.Type.ime())
    }

    private fun sizePlayer() {
        val height = ui.root.height
        if (height == 0) return
        val compact = height / resources.displayMetrics.density < 480
        ui.header.isVisible = !fullScreen && !compact
        ui.section.isVisible = !compact
        ui.guide.isVisible = !fullScreen
        val desired = if (fullScreen) height else minOf(ui.root.width * 9 / 16, height * 39 / 100)
        if (ui.stage.layoutParams.height != desired) {
            ui.stage.updateLayoutParams<ViewGroup.LayoutParams> { this.height = desired }
        }
    }

    private fun setFullScreen(enabled: Boolean) {
        fullScreen = enabled
        exitFullScreen.isEnabled = enabled
        ui.exitFullScreen.isVisible = enabled && ui.cover.isVisible
        val controller = WindowCompat.getInsetsController(window, ui.root)
        if (enabled) {
            hideKeyboard()
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        sizePlayer()
        if (!enabled) ui.list.requestFocus()
    }

    private fun fetch(restoreUrl: String? = null, restorePlay: Boolean = false) {
        if (loading) return
        loading = true
        filterJob?.cancel()
        ui.reload.isEnabled = false
        ui.reload.alpha = 0.4f
        ui.list.isVisible = false
        ui.count.text = ""
        ui.status.isVisible = true
        ui.loading.isVisible = true
        ui.retryList.isVisible = false
        ui.message.setText(R.string.loading)
        scope.launch {
            var error = R.string.load_failed
            try {
                val result = withContext(Dispatchers.IO) {
                    Playlist.download()
                }
                if (result.isNotEmpty()) {
                    channels = result
                    if (restoreUrl != null) {
                        channels.firstOrNull { it.url == restoreUrl || restoreUrl in it.backups }
                            ?.let { select(it, restorePlay, it.backups.indexOf(restoreUrl) + 1) }
                    }
                    error = 0
                } else {
                    error = R.string.empty_playlist
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Keep the last good list on a failed refresh.
            }
            loading = false
            ui.reload.isEnabled = true
            ui.reload.alpha = 1f
            ui.loading.isVisible = false
            if (error != 0) Toast.makeText(this@MainActivity, error, Toast.LENGTH_LONG).show()
            if (channels.isEmpty()) {
                ui.retryList.isVisible = true
                ui.message.setText(error)
            } else {
                filter(immediate = true)
            }
        }
    }

    private fun filter(immediate: Boolean = false) {
        filterJob?.cancel()
        val query = ui.search.text.toString().trim()
        val source = channels
        filterJob = scope.launch {
            if (!immediate && query.isNotEmpty()) delay(100)
            val visible = if (query.isEmpty()) source else withContext(Dispatchers.Default) {
                source.filter {
                    it.name.contains(query, ignoreCase = true) ||
                        it.category.contains(query, ignoreCase = true)
                }
            }
            adapter.channels = visible
            ui.count.text = getString(R.string.count, visible.size)
            ui.status.isVisible = visible.isEmpty()
            ui.message.setText(R.string.no_results)
            ui.list.isVisible = visible.isNotEmpty()
            ui.list.setSelection(0)
        }
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            ui.video.keepScreenOn = isPlaying
        }

        override fun onPlayerError(error: PlaybackException) = tryBackup()

        override fun onPlaybackStateChanged(playbackState: Int) {
            bufferTimeout?.cancel()
            if (playbackState == Player.STATE_ENDED) tryBackup()
            if (playbackState == Player.STATE_BUFFERING && selected?.stream(streamIndex + 1) != null) {
                val current = attempt
                bufferTimeout = scope.launch {
                    delay(15_000)
                    if (current == attempt && player?.playbackState == Player.STATE_BUFFERING) tryBackup()
                }
            }
        }
    }

    private fun tryBackup() {
        val current = attempt
        // Wait for ExoPlayer to finish reporting the failure before preparing a new stream.
        ui.video.post {
            if (current != attempt) return@post
            val channel = selected ?: return@post
            val active = player ?: return@post
            if (channel.stream(streamIndex + 1) != null) {
                select(channel, active.playWhenReady, streamIndex + 1)
            } else {
                attempt++
                streamFailed()
            }
        }
    }

    private fun select(channel: Channel, autoPlay: Boolean = true, index: Int = 0) {
        val url = channel.stream(index) ?: return
        attempt++
        bufferTimeout?.cancel()
        streamIndex = index
        selected = channel
        adapter.currentUrl = channel.url
        ui.cover.isVisible = false
        ui.exitFullScreen.isVisible = false
        ui.video.useController = true
        playOnReturn = autoPlay
        val active = player ?: return
        val item = MediaItem.Builder().setUri(url)
            .setMimeType(MimeTypes.APPLICATION_M3U8).build()
        active.setMediaItem(item)
        active.prepare()
        active.playWhenReady = autoPlay
    }

    private fun streamFailed() {
        ui.video.keepScreenOn = false
        ui.video.useController = false
        ui.cover.isVisible = true
        ui.exitFullScreen.isVisible = fullScreen
        ui.signal.isVisible = false
        ui.prompt.setText(R.string.stream_failed)
        ui.retryStream.isVisible = true
        Toast.makeText(this, R.string.stream_failed, Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        updater.resume()
        if (player == null) {
            player = ExoPlayer.Builder(this).build().apply {
                setAudioAttributes(AudioAttributes.DEFAULT, true)
                setHandleAudioBecomingNoisy(true)
                addListener(listener)
            }
            ui.video.player = player
            selected?.let { select(it, playOnReturn, streamIndex) }
        }
    }

    override fun onPause() {
        updater.pause()
        attempt++
        bufferTimeout?.cancel()
        playOnReturn = player?.playWhenReady == true
        ui.video.keepScreenOn = false
        ui.video.player = null
        player?.removeListener(listener)
        player?.release()
        player = null
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("channel", selected?.stream(streamIndex))
        outState.putBoolean("playing", player?.playWhenReady ?: playOnReturn)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        updater.close()
        scope.cancel()
        super.onDestroy()
    }
}
