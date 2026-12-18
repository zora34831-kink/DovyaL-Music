package dovyal.music

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

data class Song(val id: Long, val title: String, val artist: String, val uri: Uri, val artwork: Uri?)

private val Ink = Color(0xFF0C0B10)
private val Panel = Color(0xFF17151D)
private val Raised = Color(0xFF211E29)
private val Muted = Color(0xFFA7A1B2)
private val Lilac = Color(0xFFC7B6FF)

class MainActivity : ComponentActivity() {
    private var controller: MediaController? by mutableStateOf(null)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var permissionGranted by mutableStateOf(false)
    private var songs by mutableStateOf<List<Song>>(emptyList())
    private var playing by mutableStateOf(false)
    private var currentTitle by mutableStateOf("Pilih lagu")
    private var currentArtist by mutableStateOf("Musik di perangkat kamu")
    private var favorites by mutableStateOf<Set<Long>>(emptySet())
    private var playlists by mutableStateOf<Map<String, Set<Long>>>(emptyMap())

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionGranted = granted
        if (granted) loadSongs()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("dovyal_music", MODE_PRIVATE)
        favorites = prefs.getStringSet("favorites", emptySet())?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
        playlists = runCatching {
            val json = JSONObject(prefs.getString("playlists", "{}") ?: "{}")
            buildMap {
                json.keys().forEach { name ->
                    val array = json.optJSONArray(name) ?: JSONArray()
                    put(name, (0 until array.length()).mapNotNull { array.optLong(it).takeIf { id -> id > 0L } }.toSet())
                }
            }
        }.getOrDefault(emptyMap())
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            try {
                controller = controllerFuture?.get()
                controller?.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        currentTitle = mediaItem?.mediaMetadata?.title?.toString() ?: "Pilih lagu"
                        currentArtist = mediaItem?.mediaMetadata?.artist?.toString() ?: "Musik di perangkat kamu"
                    }
                })
            } catch (_: Exception) { }
        }, ContextCompat.getMainExecutor(this))
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        permissionGranted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        if (permissionGranted) loadSongs()
        setContent {
            DovyalTheme {
                MusicHome(
                    songs = songs, permissionGranted = permissionGranted,
                    title = currentTitle, artist = currentArtist, playing = playing,
                    favorites = favorites, playlists = playlists, player = controller, currentSongId = controller?.currentMediaItem?.mediaId,
                    onRequestPermission = { permissionLauncher.launch(permission) },
                    onPlay = { index -> playSong(index) },
                    onToggle = { controller?.let { if (it.isPlaying) it.pause() else if (it.mediaItemCount > 0) it.play() } },
                    onNext = { controller?.seekToNextMediaItem() },
                    onPrevious = { controller?.seekToPreviousMediaItem() },
                    onFavorite = { song -> toggleFavorite(song.id) },
                    onCreatePlaylist = { name -> createPlaylist(name) },
                    onAddSongToPlaylist = { name, song -> addSongToPlaylist(name, song.id) },
                    onPlayStream = { url -> playStream(url) }
                )
            }
        }
    }

    private fun toggleFavorite(id: Long) {
        favorites = if (id in favorites) favorites - id else favorites + id
        getSharedPreferences("dovyal_music", MODE_PRIVATE).edit().putStringSet("favorites", favorites.map { it.toString() }.toSet()).apply()
    }

    private fun createPlaylist(name: String) {
        val clean = name.trim()
        if (clean.isBlank() || playlists.containsKey(clean)) return
        playlists = playlists + (clean to emptySet())
        savePlaylists()
    }

    private fun addSongToPlaylist(name: String, songId: Long) {
        val current = playlists[name] ?: emptySet()
        playlists = playlists + (name to (current + songId))
        savePlaylists()
    }

    private fun savePlaylists() {
        val json = JSONObject()
        playlists.forEach { (name, ids) -> json.put(name, JSONArray(ids.toList())) }
        getSharedPreferences("dovyal_music", MODE_PRIVATE).edit().putString("playlists", json.toString()).apply()
    }

    private fun loadSongs() {
        val list = mutableListOf<Song>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM_ID)
        contentResolver.query(collection, projection, MediaStore.Audio.Media.IS_MUSIC + " != 0", null, MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC")?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val albumId = cursor.getLong(albumCol)
                val artwork = if (albumId > 0L) Uri.parse("content://media/external/audio/albumart/$albumId") else null
                list += Song(id, cursor.getString(titleCol) ?: "Tanpa judul", cursor.getString(artistCol) ?: "Artis tidak diketahui", ContentUris.withAppendedId(collection, id), artwork)
            }
        }
        songs = list
    }

    private fun playStream(rawUrl: String) {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return
        val item = MediaItem.Builder().setUri(url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Streaming online").setArtist("DovyaL").build()).build()
        controller?.setMediaItem(item)
        controller?.prepare()
        controller?.play()
        currentTitle = "Streaming online"
        currentArtist = "DovyaL"
    }

    private fun playSong(index: Int) {
        if (index !in songs.indices) return
        val items = songs.map { song ->
            MediaItem.Builder().setMediaId(song.id.toString()).setUri(song.uri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).build()).build()
        }
        controller?.setMediaItems(items, index, 0L)
        controller?.prepare()
        controller?.play()
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }
}

@Composable
fun DovyalTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Lilac, secondary = Color(0xFFA99AE0),
            background = Ink, surface = Panel,
            onBackground = Color(0xFFF6F3FA), onSurface = Color(0xFFF6F3FA)
        ),
        content = content
    )
}

@Composable
fun MusicHome(
    songs: List<Song>, permissionGranted: Boolean, title: String, artist: String,
    playing: Boolean, favorites: Set<Long>, playlists: Map<String, Set<Long>>, player: MediaController?, currentSongId: String?,
    onRequestPermission: () -> Unit, onPlay: (Int) -> Unit, onToggle: () -> Unit,
    onNext: () -> Unit, onPrevious: () -> Unit, onFavorite: (Song) -> Unit,
    onCreatePlaylist: (String) -> Unit, onAddSongToPlaylist: (String, Song) -> Unit,
    onPlayStream: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var showFavorites by remember { mutableStateOf(false) }
    var showPlayer by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var shuffle by remember { mutableStateOf(false) }
    var repeatMode by remember { mutableIntStateOf(Player.REPEAT_MODE_OFF) }
    var selectedPlaylist by remember { mutableStateOf<String?>(null) }
    var menuSong by remember { mutableStateOf<Song?>(null) }
    var createForSong by remember { mutableStateOf<Song?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var showStreamDialog by remember { mutableStateOf(false) }
    var streamUrl by remember { mutableStateOf("") }
    var streamError by remember { mutableStateOf<String?>(null) }
    val filtered = songs.filter { (!showFavorites || it.id in favorites) && (selectedPlaylist == null || it.id in (playlists[selectedPlaylist] ?: emptySet())) && (it.title.contains(query, true) || it.artist.contains(query, true)) }

    LaunchedEffect(player) {
        while (true) {
            player?.let {
                position = it.currentPosition.coerceAtLeast(0L)
                duration = it.duration.takeIf { d -> d > 0L && d != androidx.media3.common.C.TIME_UNSET } ?: 0L
                shuffle = it.shuffleModeEnabled
                repeatMode = it.repeatMode
            }
            delay(450)
        }
    }

    if (showPlayer) {
        FullPlayer(
            title = title, artist = artist, playing = playing,
            position = position, duration = duration,
            artwork = songs.firstOrNull { it.id.toString() == currentSongId }?.artwork,
            favorite = songs.firstOrNull { it.id.toString() == currentSongId }?.let { it.id in favorites } ?: false,
            shuffle = shuffle, repeatMode = repeatMode,
            onDismiss = { showPlayer = false }, onToggle = onToggle,
            onNext = onNext, onPrevious = onPrevious,
            onSeek = { player?.seekTo(it) },
            onShuffle = { shuffle = !shuffle; player?.shuffleModeEnabled = shuffle },
            onRepeat = {
                repeatMode = when (repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                player?.repeatMode = repeatMode
            },
            onFavorite = { songs.firstOrNull { it.id.toString() == currentSongId }?.let(onFavorite) }
        )
    }

    if (showStreamDialog) {
        AlertDialog(
            onDismissRequest = { showStreamDialog = false; streamError = null },
            title = { Text("Putar tautan streaming") },
            text = {
                Column {
                    Text("Masukkan tautan audio, HLS (.m3u8), atau DASH (.mpd) yang boleh kamu akses.", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(value = streamUrl, onValueChange = { streamUrl = it; streamError = null },
                        singleLine = true, label = { Text("https://...") }, isError = streamError != null)
                    streamError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = streamUrl.trim()
                    if (url.startsWith("https://", true) || url.startsWith("http://", true)) {
                        onPlayStream(url); showStreamDialog = false; streamUrl = ""; streamError = null
                    } else streamError = "Masukkan tautan http:// atau https:// yang valid."
                }) { Text("Putar") }
            },
            dismissButton = { TextButton(onClick = { showStreamDialog = false; streamError = null }) { Text("Batal") } }
        )
    }

    if (showCreatePlaylist) {
        AlertDialog(
            onDismissRequest = { showCreatePlaylist = false },
            title = { Text("Playlist baru") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName, onValueChange = { newPlaylistName = it },
                    singleLine = true, label = { Text("Nama playlist") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = newPlaylistName.trim()
                    if (name.isNotEmpty()) {
                        onCreatePlaylist(name)
                        createForSong?.let { onAddSongToPlaylist(name, it) }
                    }
                    showCreatePlaylist = false
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Batal") } }
        )
    }

    Scaffold(
        containerColor = Ink,
        bottomBar = {
            if ((player?.mediaItemCount ?: 0) > 0) {
                Column(
                    Modifier.fillMaxWidth().background(Panel).clickable { showPlayer = true }
                        .padding(start = 16.dp, end = 8.dp, top = 9.dp, bottom = 9.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ArtworkTile(Modifier.size(44.dp), 14.dp, songs.firstOrNull { it.id.toString() == currentSongId }?.artwork)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 11.sp)
                        }
                        IconButton(onClick = onPrevious) { Icon(Icons.Default.SkipPrevious, null, tint = Color.White) }
                        IconButton(onClick = onToggle) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Lilac) }
                        IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, null, tint = Color.White) }
                    }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 28.dp, bottom = 20.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("DOVYAL", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text("MUSIC LIBRARY", color = Lilac, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.5.sp)
                    }
                    Box(Modifier.size(40.dp).clip(CircleShape).background(Raised), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.GraphicEq, null, tint = Lilac, modifier = Modifier.size(20.dp))
                    }
                }
                Spacer(Modifier.height(30.dp))
                Text("Koleksi musik", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp)
                Text("Semua yang tersimpan di perangkat ini.", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(20.dp))
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Cari judul atau artis", color = Muted, fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, null, tint = Muted) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, null) } },
                    singleLine = true, shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Lilac, unfocusedBorderColor = Color(0xFF302C38),
                        focusedContainerColor = Panel, unfocusedContainerColor = Panel
                    )
                )
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LibraryFilter("Semua", !showFavorites && selectedPlaylist == null) { showFavorites = false; selectedPlaylist = null }
                    LibraryFilter("Favorit", showFavorites && selectedPlaylist == null) { showFavorites = true; selectedPlaylist = null }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { showStreamDialog = true }) {
                        Icon(Icons.Default.Link, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Tautan", fontSize = 12.sp)
                    }
                    TextButton(onClick = { createForSong = null; newPlaylistName = ""; showCreatePlaylist = true }) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Playlist", fontSize = 12.sp)
                    }
                }
                if (playlists.isNotEmpty()) {
                    Spacer(Modifier.height(9.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        playlists.keys.forEach { name ->
                            LibraryFilter(name, selectedPlaylist == name) { showFavorites = false; selectedPlaylist = if (selectedPlaylist == name) null else name }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
            if (!permissionGranted) {
                item {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Panel).padding(18.dp)) {
                        Text("Akses koleksi musik", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(5.dp))
                        Text("Izinkan akses audio agar lagu di perangkat dapat ditampilkan.", color = Muted, fontSize = 12.sp)
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = onRequestPermission, shape = RoundedCornerShape(12.dp)) { Text("Berikan izin") }
                    }
                }
            } else if (filtered.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(if (showFavorites) Icons.Default.FavoriteBorder else Icons.Default.LibraryMusic, null, tint = Muted, modifier = Modifier.size(34.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            when {
                                showFavorites && favorites.isEmpty() -> "Belum ada lagu favorit"
                                songs.isEmpty() -> "Belum ada lagu di perangkat"
                                else -> "Tidak ada hasil pencarian"
                            },
                            color = Muted, fontSize = 13.sp
                        )
                    }
                }
            } else {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (showFavorites) "FAVORIT" else "SEMUA LAGU", color = Muted, fontSize = 10.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        Text("${filtered.size} lagu", color = Muted, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                }
                items(filtered, key = { it.id }) { song ->
                    val index = songs.indexOf(song)
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .clickable { onPlay(index) }
                            .padding(vertical = 9.dp, horizontal = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArtworkTile(Modifier.size(48.dp), 13.dp, song.artwork)
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(song.title, color = Color(0xFFF4F1F8), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            Spacer(Modifier.height(3.dp))
                            Text(song.artist, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { onFavorite(song) }) {
                            Icon(
                                if (song.id in favorites) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                null,
                                tint = if (song.id in favorites) Color(0xFFE7A9C2) else Muted,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        IconButton(onClick = { menuSong = song }) { Icon(Icons.Default.MoreVert, null, tint = Muted) }
                        DropdownMenu(expanded = menuSong?.id == song.id, onDismissRequest = { menuSong = null }) {
                            DropdownMenuItem(text = { Text("Buat playlist baru") }, onClick = { createForSong = song; newPlaylistName = ""; menuSong = null; showCreatePlaylist = true })
                            playlists.keys.forEach { name ->
                                DropdownMenuItem(text = { Text("Tambah ke $name") }, onClick = { onAddSongToPlaylist(name, song); menuSong = null })
                            }
                        }
                        IconButton(onClick = { onPlay(index) }) { Icon(Icons.Default.PlayArrow, null, tint = Lilac) }
                    }
                    HorizontalDivider(color = Color(0xFF282530), thickness = 0.7.dp)
                }
            }
        }
    }
}

@Composable
private fun LibraryFilter(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) Color(0xFF302941) else Color.Transparent,
        border = if (selected) null else BorderStroke(1.dp, Color(0xFF302C38))
    ) {
        Text(label, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = if (selected) Lilac else Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ArtworkTile(modifier: Modifier = Modifier, radius: androidx.compose.ui.unit.Dp = 18.dp, artwork: Uri? = null) {
    Box(modifier.clip(RoundedCornerShape(radius)).background(Brush.linearGradient(listOf(Color(0xFF393047), Color(0xFF211D2A)))), contentAlignment = Alignment.Center) {
        if (artwork != null) AsyncImage(model = artwork, contentDescription = "Sampul album", modifier = Modifier.fillMaxSize())
        else Icon(Icons.Default.GraphicEq, null, tint = Color(0xFFD1C3FF), modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun FullPlayer(
    title: String, artist: String, playing: Boolean, position: Long, duration: Long, artwork: Uri?,
    favorite: Boolean, shuffle: Boolean, repeatMode: Int,
    onDismiss: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onPrevious: () -> Unit,
    onSeek: (Long) -> Unit, onShuffle: () -> Unit, onRepeat: () -> Unit, onFavorite: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Ink) {
            Column(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.KeyboardArrowDown, "Tutup pemutar", tint = Color.White, modifier = Modifier.size(30.dp)) }
                    Spacer(Modifier.weight(1f))
                    Text("SEDANG DIPUTAR", color = Muted, fontSize = 10.sp, letterSpacing = 2.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onFavorite) { Icon(if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Favorit", tint = if (favorite) Color(0xFFE7A9C2) else Muted) }
                }
                Spacer(Modifier.weight(0.55f))
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(30.dp)).background(Brush.linearGradient(listOf(Color(0xFF3A3148), Color(0xFF1D1A25)))), contentAlignment = Alignment.Center) {
                    if (artwork != null) AsyncImage(model = artwork, contentDescription = "Sampul album", modifier = Modifier.fillMaxSize())
                    else Icon(Icons.Default.GraphicEq, null, tint = Color(0xFFD2C5FF), modifier = Modifier.size(92.dp))
                }
                Spacer(Modifier.height(38.dp))
                Column(Modifier.fillMaxWidth()) {
                    Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                    Text(artist, color = Muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(24.dp))
                Slider(
                    value = if (duration > 0) position.coerceIn(0L, duration).toFloat() else 0f,
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..(duration.coerceAtLeast(1L).toFloat()),
                    enabled = duration > 0,
                    colors = SliderDefaults.colors(thumbColor = Lilac, activeTrackColor = Lilac, inactiveTrackColor = Color(0xFF393441))
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTime(position), color = Muted, fontSize = 11.sp)
                    Text(formatTime(duration), color = Muted, fontSize = 11.sp)
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = onShuffle) { Icon(Icons.Default.Shuffle, null, tint = if (shuffle) Lilac else Muted) }
                    IconButton(onClick = onPrevious, modifier = Modifier.size(52.dp)) { Icon(Icons.Default.SkipPrevious, null, tint = Color.White, modifier = Modifier.size(34.dp)) }
                    Surface(onClick = onToggle, shape = CircleShape, color = Lilac, modifier = Modifier.size(68.dp)) {
                        Box(contentAlignment = Alignment.Center) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Ink, modifier = Modifier.size(34.dp)) }
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(52.dp)) { Icon(Icons.Default.SkipNext, null, tint = Color.White, modifier = Modifier.size(34.dp)) }
                    IconButton(onClick = onRepeat) {
                        Icon(if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, null, tint = if (repeatMode != Player.REPEAT_MODE_OFF) Lilac else Muted)
                    }
                }
                Spacer(Modifier.weight(0.7f))
            }
        }
    }
}

private fun formatTime(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000L
    return "%d:%02d".format(total / 60L, total % 60L)
}
