package app.sona.music

import android.content.pm.ActivityInfo
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi

@UnstableApi
class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_OPEN_PLAYER = "app.sona.music.OPEN_PLAYER"
    }
    private val musicModel by lazy { androidx.lifecycle.ViewModelProvider(this)[MusicViewModel::class.java] }

    private val libraryObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { musicModel.audioLibraryChanged() }
    }
    private var observing = false

    override fun onStart() {
        super.onStart()
        musicModel.setUiActive(true)
        (application as MusicApplication).floatingLyrics.setUiVisible(true)
        if (canReadLocalMusic(this)) observing = runCatching {
            contentResolver.registerContentObserver(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true, libraryObserver)
        }.isSuccess
        musicModel.refreshLocalMusic()
    }
    override fun onStop() {
        if (observing) {
            contentResolver.unregisterContentObserver(libraryObserver)
            observing = false
        }
        musicModel.setUiActive(false)
        (application as MusicApplication).floatingLyrics.setUiVisible(false)
        super.onStop()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openIntentDestination(intent)
    }
    override fun onResume() {
        super.onResume()
        (application as MusicApplication).floatingLyrics.refreshPermission()
    }
    private fun openIntentDestination(intent: Intent) {
        if (intent.action != ACTION_OPEN_PLAYER) return
        musicModel.lyricsVisible = false
        musicModel.queueVisible = false
        musicModel.outputVisible = false
        // Keep the request while the media controller restores the current song.
        musicModel.playerExpanded = true
        intent.action = Intent.ACTION_MAIN
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let {
            musicModel.restoreNavigation(it)
            musicModel.playerExpanded = it.getBoolean("playerExpanded", musicModel.playerExpanded)
            musicModel.deskLyricsOpen = it.getBoolean("deskLyricsOpen", musicModel.deskLyricsOpen)
        }
        openIntentDestination(intent)
        // Apply before the controller reconnects; a missing song during restoration must not
        // force an already expanded landscape player back to portrait.
        updatePlayerOrientation(musicModel.playerExpanded, musicModel.forcedLandscape)
        enableEdgeToEdge()
        setContent {
            val model: MusicViewModel = viewModel()
            BoxWithConstraints(Modifier.fillMaxSize()) {
            // Device orientation may describe the display while an OEM window is still portrait.
            val landscape = maxWidth > maxHeight
            val expanded = model.playerExpanded && model.current != null
            // The expanded player is the only page allowed to rotate: turning it is what opens
            // desk mode, and every other page stays locked to portrait.
            LaunchedEffect(model.playerExpanded, model.forcedLandscape) {
                updatePlayerOrientation(model.playerExpanded, model.forcedLandscape)
            }
            LaunchedEffect(expanded, landscape, model.playerExpanded) {
                model.updateDeskMode(expanded && landscape)
                if (model.deskMode) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            SonaTheme(model.theme) { dark, scheme ->
                SonaApp(model, dark, scheme)
            }
            }
        }
    }

    private fun updatePlayerOrientation(expanded: Boolean, forcedLandscape: Boolean) {
        val orientation = when {
            !expanded -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            forcedLandscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    override fun onSaveInstanceState(outState: Bundle) {
        musicModel.saveNavigation(outState)
        outState.putBoolean("playerExpanded", musicModel.playerExpanded)
        outState.putBoolean("deskLyricsOpen", musicModel.deskLyricsOpen)
        super.onSaveInstanceState(outState)
    }
}
