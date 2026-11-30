package dev.robdavis.arkaine

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.robdavis.arkaine.data.ArkaineFile
import dev.robdavis.arkaine.data.Tag
import kotlinx.coroutines.launch

private fun formatTime(seconds: Int): String {
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

// One shared player for all inline audio rows so starting a track stops the previous one,
// and playback survives rows scrolling off screen.
class AudioController(context: Context) {
    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(context.arkaine.client)))
        // Pause for calls/other apps and when headphones are unplugged.
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build()
    var current by mutableStateOf<String?>(null)
    var playing by mutableStateOf(false)

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        })
    }

    fun toggle(file: ArkaineFile) {
        if (current == file.fileName) {
            if (player.isPlaying) player.pause() else player.play()
        } else {
            player.setMediaItem(MediaItem.fromUri(file.streamUrl))
            player.prepare(); player.play()
            current = file.fileName
        }
    }

    fun seekBy(ms: Long) {
        val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + ms).coerceIn(0, duration))
    }

    fun release() = player.release()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioRow(file: ArkaineFile, audio: AudioController, modifier: Modifier = Modifier) {
    val api = LocalContext.current.arkaine.api
    val scope = rememberCoroutineScope()
    val active = audio.current == file.fileName
    val tags = remember(file.fileName) { mutableStateListOf<Tag>().apply { addAll(file.raw.tags) } }
    var showAdd by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableStateOf(0L) }
    var duration by remember { mutableStateOf(0L) }

    LaunchedEffect(active) {
        if (!active) { position = 0; duration = 0; return@LaunchedEffect }
        while (true) {
            position = audio.player.currentPosition
            duration = audio.player.duration.takeIf { it > 0 } ?: 0
            delay(500)
        }
    }

    fun update(block: suspend () -> List<Tag>) {
        scope.launch {
            try {
                val result = block()
                tags.clear(); tags.addAll(result.filter { it.fileName == file.fileName })
                error = null
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    Card(modifier.fillMaxWidth().padding(4.dp)) {
        Column(Modifier.padding(8.dp)) {
            Text("\uD83C\uDFB5 ${file.name}", style = MaterialTheme.typography.titleSmall, maxLines = 2)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Button({ audio.toggle(file) }) { Text(if (active && audio.playing) "Pause" else "Play") }
                OutlinedButton({ audio.seekBy(-10_000) }, enabled = active) { Text("-10s") }
                OutlinedButton({ audio.seekBy(10_000) }, enabled = active) { Text("+10s") }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(formatTime((position / 1000).toInt()), style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                    onValueChange = { if (active && duration > 0) { position = (it * duration).toLong(); audio.player.seekTo(position) } },
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                )
                Text(formatTime((duration / 1000).toInt()), style = MaterialTheme.typography.labelSmall)
            }
            if (tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { tag ->
                        AssistChip(
                            onClick = {
                                if (tag.timestamp > 0) {
                                    if (!active) audio.toggle(file)
                                    audio.player.seekTo(tag.timestamp * 1000L)
                                }
                            },
                            label = { Text(tag.name + if (tag.timestamp > 0) " ${formatTime(tag.timestamp)}" else "") }
                        )
                    }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth(), Arrangement.End) {
                TextButton({ showDelete = true }, enabled = tags.isNotEmpty()) { Text("Remove tag") }
                TextButton({ showAdd = true }) { Text("Add tag") }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var time by remember { mutableStateOf(if (active) (audio.player.currentPosition / 1000).toString() else "0") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Add a tag") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(time, { time = it.filter(Char::isDigit) }, label = { Text("Timestamp (seconds)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    showAdd = false
                    update { api.addTag(name.trim(), file.fileName, time.toIntOrNull() ?: 0) }
                }) { Text("Save") }
            },
            dismissButton = { TextButton({ showAdd = false }) { Text("Cancel") } }
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("Delete a tag") },
            text = {
                Column {
                    tags.forEach { tag ->
                        TextButton({
                            showDelete = false
                            update { api.deleteTag(tag.id) }
                        }) { Text(tag.name + if (tag.timestamp > 0) " ${formatTime(tag.timestamp)}" else "") }
                    }
                }
            },
            confirmButton = { TextButton({ showDelete = false }) { Text("Done") } }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaPlayer(file: ArkaineFile, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val api = context.arkaine.api
    val scope = rememberCoroutineScope()
    val tags = remember(file.fileName) { mutableStateListOf<Tag>().apply { addAll(file.raw.tags) } }
    var showAdd by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val player = remember(file.streamUrl) {
        val factory = DefaultMediaSourceFactory(OkHttpDataSource.Factory(context.arkaine.client))
        ExoPlayer.Builder(context).setMediaSourceFactory(factory)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
            setMediaItem(MediaItem.fromUri(file.streamUrl)); prepare(); playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }

    fun seekBy(ms: Long) {
        val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + ms).coerceIn(0, duration))
    }

    fun update(block: suspend () -> List<Tag>) {
        scope.launch {
            try {
                val result = block()
                tags.clear(); tags.addAll(result.filter { it.fileName == file.fileName })
                error = null
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    Column(modifier) {
        AndroidView({
            PlayerView(it).apply {
                this.player = player
                setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            }
        }, Modifier.fillMaxWidth().weight(1f))

        Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
            OutlinedButton({ seekBy(-10_000) }) { Text("-10s") }
            OutlinedButton({ seekBy(10_000) }) { Text("+10s") }
        }

        Column(Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                tags.forEach { tag ->
                    AssistChip(
                        onClick = { if (tag.timestamp > 0) player.seekTo(tag.timestamp * 1000L) },
                        label = { Text(tag.name + if (tag.timestamp > 0) " ${formatTime(tag.timestamp)}" else "") }
                    )
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) }
        Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.End) {
            TextButton({ showDelete = true }, enabled = tags.isNotEmpty()) { Text("Remove tag") }
            TextButton({ showAdd = true }) { Text("Add tag") }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var time by remember { mutableStateOf((player.currentPosition / 1000).toString()) }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Add a tag") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(time, { time = it.filter(Char::isDigit) }, label = { Text("Timestamp (seconds)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    showAdd = false
                    update { api.addTag(name.trim(), file.fileName, time.toIntOrNull() ?: 0) }
                }) { Text("Save") }
            },
            dismissButton = { TextButton({ showAdd = false }) { Text("Cancel") } }
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("Delete a tag") },
            text = {
                Column {
                    tags.forEach { tag ->
                        TextButton({
                            showDelete = false
                            update { api.deleteTag(tag.id) }
                        }) { Text(tag.name + if (tag.timestamp > 0) " ${formatTime(tag.timestamp)}" else "") }
                    }
                }
            },
            confirmButton = { TextButton({ showDelete = false }) { Text("Done") } }
        )
    }
}
