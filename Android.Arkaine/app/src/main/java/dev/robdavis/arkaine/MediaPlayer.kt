package dev.robdavis.arkaine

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
        ExoPlayer.Builder(context).setMediaSourceFactory(factory).build().apply {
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
