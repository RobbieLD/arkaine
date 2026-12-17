package dev.robdavis.arkaine

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import androidx.compose.foundation.lazy.grid.GridItemSpan
import coil3.request.ImageRequest
import coil3.size.Size as CoilSize
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import dev.robdavis.arkaine.data.ArkaineFile
import dev.robdavis.arkaine.data.UnauthorizedException
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Root() } } }
    }
}

private enum class Screen { Loading, ConnectionError, Login, Browser }

@Composable
fun Root() {
    val app = LocalContext.current.arkaine
    val activity = LocalContext.current as FragmentActivity
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf(Screen.Loading) }
    var locked by remember { mutableStateOf(false) }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var sessionCheck by remember { mutableIntStateOf(0) }

    fun lockEnabled() = app.cookieJar.biometricLock

    LaunchedEffect(sessionCheck) {
        screen = Screen.Loading
        try {
            val signedIn = app.cookieJar.baseUrl.isNotBlank() && app.api.isLoggedIn()
            locked = signedIn && lockEnabled()
            if (!signedIn) {
                app.cookieJar.clear()
                app.clearImageCache()
            }
            screen = if (signedIn) Screen.Browser else Screen.Login
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            connectionError = e.message ?: "Could not connect to Arkaine"
            screen = Screen.ConnectionError
        }
    }

    // Re-lock whenever the app goes to the background.
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && screen == Screen.Browser && lockEnabled()) locked = true
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }

    fun signOut() {
        scope.launch {
            app.api.logout()
            app.cookieJar.clear()
            app.clearImageCache()
            locked = false
            screen = Screen.Login
        }
    }

    when (screen) {
        Screen.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        Screen.ConnectionError -> Column(
            Modifier.fillMaxSize().padding(24.dp),
            Arrangement.Center,
            Alignment.CenterHorizontally
        ) {
            Text("Could not check your saved login", style = MaterialTheme.typography.titleLarge)
            Text(connectionError.orEmpty(), color = MaterialTheme.colorScheme.error)
            Button({ sessionCheck++ }) { Text("Retry") }
            TextButton({
                app.cookieJar.clear()
                app.clearImageCache()
                locked = false
                screen = Screen.Login
            }) { Text("Sign in again") }
        }
        Screen.Login -> LoginScreen {
            locked = lockEnabled()
            screen = Screen.Browser
        }
        Screen.Browser -> Box(Modifier.fillMaxSize()) {
            // The browser stays composed under the lock so the current folder, scroll position and audio survive.
            BrowserScreen(onSignedOut = { locked = false; screen = Screen.Login }, onLogout = ::signOut)
            if (locked) LockScreen(onUnlocked = { locked = false }, onSignOut = ::signOut)
        }
    }
}

@Composable
fun LockScreen(onUnlocked: () -> Unit, onSignOut: () -> Unit) {
    val activity = LocalContext.current as FragmentActivity
    var message by remember { mutableStateOf<String?>(null) }
    var prompting by remember { mutableStateOf(false) }
    var autoPrompted by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<androidx.biometric.BiometricPrompt?>(null) }
    val canUnlock = activity.canAuthenticate()
    val currentOnUnlocked by rememberUpdatedState(onUnlocked)

    fun unlock() {
        if (prompting || !activity.canAuthenticate()) return
        message = null
        prompting = true
        prompt = activity.promptUnlock(
            { prompting = false; currentOnUnlocked() },
            { prompting = false; message = it }
        )
    }

    DisposableEffect(activity) {
        fun autoUnlock() {
            if (!autoPrompted) {
                autoPrompted = true
                unlock()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) autoUnlock()
        }
        activity.lifecycle.addObserver(observer)
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) autoUnlock()
        onDispose {
            activity.lifecycle.removeObserver(observer)
            prompt?.cancelAuthentication()
        }
    }
    BackHandler { activity.finish() }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("Unlock your saved login", style = MaterialTheme.typography.headlineSmall)
            Text("Use your fingerprint, another enrolled biometric, or your device screen lock.")
            if (!canUnlock) Text("Device authentication is unavailable. Set it up in Android settings or sign out and log in again.")
            message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            Spacer(Modifier.height(16.dp))
            Button({ unlock() }, enabled = canUnlock && !prompting) { Text("Unlock") }
            TextButton(onSignOut) { Text("Sign out") }
        }
    }
}

@Composable
fun LoginScreen(onDone: () -> Unit) {
    val app = LocalContext.current.arkaine
    val scope = rememberCoroutineScope()
    val activity = LocalContext.current as FragmentActivity
    var server by remember { mutableStateOf(app.cookieJar.baseUrl) }
    var user by remember { mutableStateOf(app.cookieJar.username) }
    var pass by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var needsCode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var useBiometrics by remember { mutableStateOf(app.cookieJar.biometricLock) }
    val biometricAvailable = activity.canAuthenticate()

    fun finishLogin() {
        app.cookieJar.username = user.trim()
        app.cookieJar.biometricLock = useBiometrics
        pass = ""
        code = ""
        onDone()
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.Center) {
        Text("Arkaine", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(16.dp))
        if (!needsCode) {
            OutlinedTextField(server, { server = it }, label = { Text("Server URL (https://...)") }, singleLine = true,
                enabled = !busy, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true,
                enabled = !busy, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true,
                enabled = !busy, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        } else {
            OutlinedTextField(code, { code = it }, label = { Text("Authentication code") }, singleLine = true,
                enabled = !busy, modifier = Modifier.fillMaxWidth())
        }
        Text("Your login is saved securely on this device until it expires or you sign out.",
            style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = useBiometrics,
                onCheckedChange = { useBiometrics = it },
                enabled = !busy && (biometricAvailable || useBiometrics)
            )
            Text("Unlock saved login with fingerprint / device lock")
        }
        if (!biometricAvailable) Text("Set up a fingerprint or screen lock in Android settings to enable this.",
            style = MaterialTheme.typography.bodySmall)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(16.dp))
        Button(enabled = !busy, onClick = {
            busy = true; error = null
            scope.launch {
                try {
                    if (!needsCode) {
                        val serverUrl = server.trim().trimEnd('/')
                        if (!serverUrl.startsWith("https://")) throw IllegalArgumentException("Server URL must start with https://")
                        if (serverUrl != app.cookieJar.baseUrl) {
                            app.cookieJar.clear()
                            app.clearImageCache()
                        }
                        app.cookieJar.baseUrl = serverUrl
                        if (app.api.login(user.trim(), pass, true)) needsCode = true else finishLogin()
                    } else {
                        app.api.twoFactor(code, true)
                        finishLogin()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: UnauthorizedException) {
                    error = "Invalid credentials"
                } catch (e: Exception) {
                    error = e.message ?: "Login failed"
                } finally {
                    busy = false
                }
            }
        }) { Text(if (needsCode) "Verify" else "Sign in") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(onSignedOut: () -> Unit, onLogout: () -> Unit) {
    val app = LocalContext.current.arkaine
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf("") }
    val items = remember { mutableStateListOf<ArkaineFile>() }
    var next by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<ArkaineFile?>(null) }
    val gridState = rememberLazyGridState()
    val activity = LocalContext.current as FragmentActivity
    var lockOn by remember { mutableStateOf(app.cookieJar.biometricLock) }
    var job by remember { mutableStateOf<Job?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    // force bypasses the in-memory folder cache (pull to refresh); more=true appends the next page.
    fun load(reset: Boolean, force: Boolean = false) {
        if (reset) {
            job?.cancel()
            val cached = app.folderCache[path]
            if (cached != null && !force) {
                items.clear(); items.addAll(cached.first); next = cached.second
                error = null; loading = false
                return
            }
        } else if (loading) return
        loading = true
        if (force) refreshing = true
        val folder = path
        job = scope.launch {
            try {
                if (reset && !force) { items.clear(); next = null }
                val res = app.api.files(folder, if (reset) null else next)
                if (reset) items.clear()
                items.addAll(res.files.map { ArkaineFile(it, app.api.base) })
                next = res.nextFileName?.takeIf { it.isNotBlank() }
                app.folderCache[folder] = items.toList() to next
                error = null
            } catch (e: UnauthorizedException) {
                app.cookieJar.clear(); onSignedOut()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message
            } finally {
                // A cancelled load finishes after its replacement has started; don't clobber the new one's state.
                if (job == coroutineContext[Job]) {
                    loading = false
                    refreshing = false
                }
            }
        }
    }

    // Remember each folder's scroll position so going back returns to where you were.
    val scrollPositions = remember { mutableMapOf<String, Pair<Int, Int>>() }
    val shownPath = remember { arrayOf<String?>(null) }
    LaunchedEffect(path) {
        shownPath[0]?.let { scrollPositions[it] = gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
        shownPath[0] = path
        load(true)
        val (index, offset) = scrollPositions[path] ?: (0 to 0)
        gridState.scrollToItem(index, offset)
    }

    val audio = remember { AudioController(app) }
    DisposableEffect(Unit) { onDispose { audio.release() } }
    LaunchedEffect(viewing) { if (viewing != null) audio.player.pause() }

    val lastVisible by remember { derivedStateOf { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 } }
    LaunchedEffect(lastVisible, items.size, next) {
        if (next != null && lastVisible >= items.size - 6) load(false)
    }

    BackHandler(enabled = viewing != null || path.isNotEmpty()) {
        if (viewing != null) viewing = null
        else path = path.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
    }

    val current = viewing
    if (current != null) {
        Viewer(current, items.filter { it.isImage }) { viewing = it }
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ path = "" }) { Text("Home") }
            TextButton({ path = if (path.startsWith("Favourites")) "" else "Favourites" }) { Text("Favourites") }
            Spacer(Modifier.weight(1f))
            TextButton({
                if (lockOn) { app.cookieJar.biometricLock = false; lockOn = false }
                else activity.promptUnlock({ app.cookieJar.biometricLock = true; lockOn = true }) { error = it }
            }, enabled = lockOn || activity.canAuthenticate()) { Text(if (lockOn) "Lock: on" else "Lock: off") }
            TextButton(onLogout) { Text("Log out") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("/", Modifier.clickable { path = "" }.padding(vertical = 6.dp), style = MaterialTheme.typography.titleSmall)
            val parts = path.split('/').filter { it.isNotEmpty() }
            parts.forEachIndexed { i, part ->
                val target = parts.take(i + 1).joinToString("/") + "/"
                Text(" ")
                Text(part, Modifier.clickable { path = target }.padding(vertical = 6.dp),
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(" /", style = MaterialTheme.typography.titleSmall)
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) }
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { load(true, force = true) },
            modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyVerticalGrid(GridCells.Adaptive(120.dp), Modifier.fillMaxSize(), gridState,
                contentPadding = PaddingValues(4.dp)) {
                itemsIndexed(items, key = { i, f -> "$i${f.fileName}" },
                    span = { _, f -> if (f.isAudio) GridItemSpan(maxLineSpan) else GridItemSpan(1) }) { _, file ->
                    if (file.isAudio) { AudioRow(file, audio); return@itemsIndexed }
                    Card(Modifier.padding(4.dp).aspectRatio(1f).clickable {
                        if (file.isDirectory) path = file.fileName else viewing = file
                    }) {
                        Box(Modifier.fillMaxSize()) {
                            Text(
                                when { file.isDirectory -> "\uD83D\uDCC1"; file.isAudio -> "\uD83C\uDFB5"
                                    file.isVideo -> "\uD83C\uDFAC"; file.isImage -> "\uD83D\uDDBC"; else -> "\uD83D\uDCC4" },
                                Modifier.align(Alignment.Center), style = MaterialTheme.typography.displaySmall
                            )
                            file.thumbUrl?.let {
                                AsyncImage(it, file.name, Modifier.fillMaxSize().clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop)
                            }
                            Text(file.name, Modifier.align(Alignment.BottomStart).padding(4.dp),
                                style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            }
            if (loading && items.isEmpty()) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        val context = LocalContext.current
        val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() }
        Text("Arkaine v${version ?: "?"}", Modifier.fillMaxWidth().navigationBarsPadding().padding(4.dp),
            style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
    }
}

@Composable
fun Viewer(file: ArkaineFile, images: List<ArkaineFile>, onChange: (ArkaineFile?) -> Unit) {
    val context = LocalContext.current
    val app = LocalContext.current.arkaine
    val scope = rememberCoroutineScope()

    Box(Modifier.fillMaxSize()) {
        when {
            file.isVideo || file.isAudio -> MediaPlayer(file, Modifier.fillMaxSize().statusBarsPadding().padding(top = 48.dp))
            file.isImage -> {
                var imageLoading by remember(file.fileName) { mutableStateOf(true) }
                var scale by remember(file.fileName) { mutableFloatStateOf(1f) }
                var offset by remember(file.fileName) { mutableStateOf(Offset.Zero) }
                val request = remember(file.streamUrl) {
                    ImageRequest.Builder(context).data(file.streamUrl).size(CoilSize(4096, 4096)).build()
                }
                AsyncImage(request, file.name,
                    Modifier.fillMaxSize()
                        .pointerInput(file.fileName) {
                            detectTapGestures(onDoubleTap = { scale = 1f; offset = Offset.Zero })
                        }
                        .pointerInput(file.fileName) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                do {
                                    val event = awaitPointerEvent()
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    // Single-finger drags only pan once zoomed in.
                                    if (event.changes.size > 1 || scale > 1f) {
                                        scale = (scale * zoom).coerceIn(1f, 8f)
                                        // Keep the scaled image covering the view instead of drifting off screen.
                                        val maxX = size.width * (scale - 1) / 2
                                        val maxY = size.height * (scale - 1) / 2
                                        offset = (offset + pan).let { Offset(it.x.coerceIn(-maxX, maxX), it.y.coerceIn(-maxY, maxY)) }
                                        event.changes.forEach { it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                    contentScale = ContentScale.Fit,
                    onState = { imageLoading = it is AsyncImagePainter.State.Loading })
                if (imageLoading) CircularProgressIndicator(Modifier.align(Alignment.Center))
                val index = images.indexOfFirst { it.fileName == file.fileName }
                Row(Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
                    TextButton({ images.getOrNull(index - 1)?.let(onChange) }, enabled = index > 0) { Text("Prev") }
                    TextButton({ images.getOrNull(index + 1)?.let(onChange) }, enabled = index in 0 until images.lastIndex) { Text("Next") }
                }
            }
            else -> Text("Unsupported file type", Modifier.align(Alignment.Center))
        }
        Row(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp)) {
            TextButton({
                val target = !file.favourite
                file.favourite = target
                scope.launch {
                    runCatching { app.api.setFavourite(file.fileName, target) }
                        .onSuccess { app.folderCache.keys.removeAll { it.startsWith("Favourites") } }
                        .onFailure { file.favourite = !target }
                }
            }) { Text(if (file.favourite) "Unfavourite" else "Favourite") }
            TextButton({ onChange(null) }) { Text("Close") }
        }
    }
}

