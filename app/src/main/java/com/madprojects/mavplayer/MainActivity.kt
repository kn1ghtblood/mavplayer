package com.madprojects.mavplayer

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import com.madprojects.mavplayer.ui.theme.MavplayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

private val client = OkHttpClient()
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MavplayerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    HlsPlayerScreen()
                }
            }
        }
    }
}

/**
 * Accepts user input and returns the final M3U8 URL.
 */
suspend fun resolvePlaylist(userInput: String, originHeader: String, refererHeader: String): String {
    //return userInput

    var url = userInput
    // refererHeader is same as main url with /
    if (!url.startsWith("https")) url = refererHeader + url

    val request = Request.Builder()
        .url(url)
        .addHeader("Origin", originHeader)
        .addHeader("Referer", refererHeader)
        .build()
    // Switch to the IO dispatcher for the network call
    return withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Request failed with code: ${response.code}")
            }
            // Return the body string (or an empty string if null)
            // val body = response.body?.string() ?: ""
            val body = response.body.string()
    // here change the video_cdn to the proper domain
            val regex = """https:\\/\\/video_cdn\.com\\/([^\\/]+)\\/seek\\/_0\.jpg""".toRegex()
            val matchResult = regex.find(body)
            val extractedId = matchResult?.groupValues?.get(1)
                ?: throw IllegalStateException("Required pattern not found in response")
    // here change the playlist_cdn to the proper domain        
            "https://playlist_cdn.com/$extractedId/playlist.m3u8"
        }
    }
}

data class VideoTrackInfo(
    val group: Tracks.Group,
    val trackIndex: Int,
    val resolution: String
)

@OptIn(UnstableApi::class)
@Composable
fun HlsPlayerScreen() {
    val context = LocalContext.current
    val activity = context as? Activity
    val coroutineScope = rememberCoroutineScope()

    val sharedPrefs = remember { context.getSharedPreferences("MavPlayerPrefs", Context.MODE_PRIVATE) }
    var inputUrl by rememberSaveable { mutableStateOf("") }
    var originHeader by remember { mutableStateOf(sharedPrefs.getString("origin_header", "") ?: "") }
    var refererHeader by remember { mutableStateOf(sharedPrefs.getString("referer_header", "") ?: "") }

    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var isPlaying by rememberSaveable { mutableStateOf(false) }

    var availableTracks by remember { mutableStateOf<List<VideoTrackInfo>>(emptyList()) }
    var showTrackSelector by remember { mutableStateOf(false) }

    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
        }
    }
    var currentParams by remember { mutableStateOf(exoPlayer.trackSelectionParameters) }

    LaunchedEffect(isPlaying) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (isPlaying) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, true)
            controller.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errorMessage = "Playback Error: ${error.localizedMessage}\nCause: ${error.cause?.message ?: "Check Network/Headers"}"
                isLoading = false
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) isLoading = false
            }

            override fun onTracksChanged(tracks: Tracks) {
                val videoTracks = mutableListOf<VideoTrackInfo>()
                for (group in tracks.groups) {
                    if (group.type == C.TRACK_TYPE_VIDEO) {
                        for (i in 0 until group.length) {
                            val format = group.getTrackFormat(i)
                            val res = if (format.height != -1) "${format.height}p" else "Quality $i"
                            videoTracks.add(VideoTrackInfo(group, i, res))
                        }
                    }
                }
                availableTracks = videoTracks.sortedByDescending { it.resolution.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
                currentParams = exoPlayer.trackSelectionParameters
            }

            override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
                currentParams = parameters
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    if (isPlaying) {
        BackHandler {
            exoPlayer.stop()
            isPlaying = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (!isPlaying) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.Start
            ) {
                Text(
                    text = "MAVPLAYER",
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified
                )
                Text(
                    text = "Minimalist HLS Client",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                
                Spacer(modifier = Modifier.height(48.dp))

                OutlinedTextField(
                    value = inputUrl,
                    onValueChange = { inputUrl = it },
                    label = { Text("Stream URL") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = originHeader,
                    onValueChange = {
                        originHeader = it
                        sharedPrefs.edit().putString("origin_header", it).apply()
                    },
                    label = { Text("Origin") },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("https://example.com") },
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = refererHeader,
                    onValueChange = {
                        refererHeader = it
                        sharedPrefs.edit().putString("referer_header", it).apply()
                    },
                    label = { Text("Referer") },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("https://example.com/") },
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(32.dp))

                Button(
                    onClick = {
                        coroutineScope.launch {
                            isLoading = true
                            errorMessage = null
                            try {
                                val headers = mutableMapOf<String, String>()
                                if (originHeader.isNotBlank()) headers["Origin"] = originHeader
                                if (refererHeader.isNotBlank()) headers["Referer"] = refererHeader

                                // Resolve the playlist URL using the provided function
                                val resolvedUrl = resolvePlaylist(inputUrl, originHeader, refererHeader)

                                if (resolvedUrl == "") {
                                    println(resolvedUrl)
                                    errorMessage = "Could not resolve playlist URL"
                                    isLoading = false
                                    return@launch
                                }
                                Log.d("playlist url",resolvedUrl)
                                val dataSourceFactory = DefaultHttpDataSource.Factory()
                                    .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                                    .setDefaultRequestProperties(headers)
                                    .setAllowCrossProtocolRedirects(true)

                                val hlsSource = HlsMediaSource.Factory(dataSourceFactory)
                                    .createMediaSource(MediaItem.fromUri(resolvedUrl.toUri()))

                                exoPlayer.setMediaSource(hlsSource)
                                exoPlayer.prepare()
                                exoPlayer.playWhenReady = true
                                isPlaying = true
                            } catch (e: Exception) {
                                errorMessage = e.message
                                isLoading = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = MaterialTheme.shapes.medium,
                    enabled = !isLoading && inputUrl.isNotBlank()
                ) { 
                    Text(
                        if (isLoading) "RESOLVING..." else "LAUNCH PLAYER",
                        fontWeight = FontWeight.Bold
                    ) 
                }

                if (isLoading) LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surface
                )
                
                errorMessage?.let { 
                    Text(
                        it, 
                        color = MaterialTheme.colorScheme.error, 
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 16.dp)
                    ) 
                }
            }
        } else {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = true
                            setShowNextButton(false)
                            setShowPreviousButton(false)
                            setFullscreenButtonClickListener { isFullScreen ->
                                activity?.requestedOrientation = if (isFullScreen) {
                                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                                } else {
                                    ActivityInfo.SCREEN_ORIENTATION_SENSOR
                                }
                            }
                            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        }
                    },
                    modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { offset ->
                            if (offset.x < size.width / 2) exoPlayer.seekBack() else exoPlayer.seekForward()
                        })
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp).align(Alignment.TopStart),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(onClick = { isPlaying = false }) { Text("← Back", color = Color.White) }
                    IconButton(onClick = { showTrackSelector = true }) { Icon(Icons.Default.Settings, "Quality", tint = Color.White) }
                }

                if (showTrackSelector) {
                    QualitySelectorDialog(
                        currentParams = currentParams,
                        tracks = availableTracks,
                        onTrackSelected = { track ->
                            val parameters = exoPlayer.trackSelectionParameters.buildUpon()
                            if (track == null) parameters.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                            else parameters.setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, track.trackIndex))
                            exoPlayer.trackSelectionParameters = parameters.build()
                            showTrackSelector = false
                        },
                        onDismiss = { showTrackSelector = false }
                    )
                }
            }
        }
    }
}

@Composable
fun QualitySelectorDialog(
    currentParams: TrackSelectionParameters,
    tracks: List<VideoTrackInfo>,
    onTrackSelected: (VideoTrackInfo?) -> Unit,
    onDismiss: () -> Unit
) {
    val hasVideoOverride = tracks.any { track -> currentParams.overrides[track.group.mediaTrackGroup] != null }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.medium) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Select Quality", style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.height(16.dp))
                LazyColumn {
                    item { QualityItem("Auto", isSelected = !hasVideoOverride) { onTrackSelected(null) } }
                    items(tracks) { track ->
                        val isOverride = currentParams.overrides[track.group.mediaTrackGroup]?.trackIndices?.contains(track.trackIndex) == true
                        QualityItem(track.resolution, isSelected = isOverride) { onTrackSelected(track) }
                    }
                }
            }
        }
    }
}

@Composable
fun QualityItem(label: String, isSelected: Boolean, onClick: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = isSelected, onClick = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text(label)
    }
}