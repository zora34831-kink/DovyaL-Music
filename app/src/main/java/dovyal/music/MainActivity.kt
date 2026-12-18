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
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

data class Song(val id: Long, val title: String, val artist: String, val uri: Uri)

class MainActivity : ComponentActivity() {
    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var permissionGranted by mutableStateOf(false)
    private var songs by mutableStateOf<List<Song>>(emptyList())
    private var playing by mutableStateOf(false)
    private var currentTitle by mutableStateOf("Pilih lagu")
    private var currentArtist by mutableStateOf("Musik di perangkat kamu")
    private var favorites by mutableStateOf<Set<Long>>(emptySet())

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionGranted = granted
        if (granted) loadSongs()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        favorites = getSharedPreferences("dovyal_music", MODE_PRIVATE).getStringSet("favorites", emptySet())?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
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
                MusicHome(songs, permissionGranted, currentTitle, currentArtist, playing, favorites,
                    onRequestPermission = { permissionLauncher.launch(permission) },
                    onPlay = { index -> playSong(index) },
                    onToggle = { controller?.let { if (it.isPlaying) it.pause() else if (it.mediaItemCount > 0) it.play() } },
                    onNext = { controller?.seekToNextMediaItem() },
                    onPrevious = { controller?.seekToPreviousMediaItem() },
                    onFavorite = { song -> toggleFavorite(song.id) })
            }
        }
    }

    private fun toggleFavorite(id: Long) {
        favorites = if (id in favorites) favorites - id else favorites + id
        getSharedPreferences("dovyal_music", MODE_PRIVATE).edit().putStringSet("favorites", favorites.map { it.toString() }.toSet()).apply()
    }

    private fun loadSongs() {
        val list = mutableListOf<Song>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST)
        contentResolver.query(collection, projection, MediaStore.Audio.Media.IS_MUSIC + " != 0", null, MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC")?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                list += Song(id, cursor.getString(titleCol) ?: "Tanpa judul", cursor.getString(artistCol) ?: "Artis tidak diketahui", ContentUris.withAppendedId(collection, id))
            }
        }
        songs = list
    }

    private fun playSong(index: Int) {
        if (index !in songs.indices) return
        val items = songs.map { song ->
            MediaItem.Builder().setUri(song.uri)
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
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFB9A4FF), secondary = Color(0xFF9C8AE8), background = Color(0xFF0D0B14), surface = Color(0xFF191622), onBackground = Color(0xFFF7F4FF), onSurface = Color(0xFFF7F4FF)), content = content)
}

@Composable
fun MusicHome(songs: List<Song>, permissionGranted: Boolean, title: String, artist: String, playing: Boolean, favorites: Set<Long>,
    onRequestPermission: () -> Unit, onPlay: (Int) -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onPrevious: () -> Unit, onFavorite: (Song) -> Unit) {
    var query by remember { mutableStateOf("") }
    var showFavorites by remember { mutableStateOf(false) }
    val filtered = songs.filter { (!showFavorites || it.id in favorites) && (it.title.contains(query, true) || it.artist.contains(query, true)) }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = {
        Row(Modifier.fillMaxWidth().background(Color(0xFF171420)).padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, color = Color.White)
                Text(artist, maxLines = 1, color = Color(0xFFB7B0C8), fontSize = 12.sp)
            }
            IconButton(onClick = onPrevious) { Icon(Icons.Default.SkipPrevious, null, tint = Color.White) }
            IconButton(onClick = onToggle) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Color(0xFFC9B8FF)) }
            IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, null, tint = Color.White) }
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 18.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("DovyaL", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text("MUSIC", fontSize = 11.sp, letterSpacing = 4.sp, color = Color(0xFFB9A4FF), fontWeight = FontWeight.Bold)
                    }
                    Box(Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF262033)), contentAlignment = Alignment.Center) { Icon(Icons.Default.GraphicEq, null, tint = Color(0xFFC9B8FF)) }
                }
                Spacer(Modifier.height(28.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Brush.linearGradient(listOf(Color(0xFF45356D), Color(0xFF211B32)))).padding(22.dp)) {
                    Column {
                        Text("RUANG MUSIKMU", color = Color(0xFFD7CCFF), fontSize = 11.sp, letterSpacing = 2.sp)
                        Spacer(Modifier.height(8.dp))
                        Text("Putar. Rasakan. Ulangi.", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        Text("Musik tetap berjalan saat aplikasi diminimalkan.", color = Color(0xFFD0C9DE), fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(24.dp))
                Text("Perpustakaan", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Cari lagu atau artis...") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, shape = RoundedCornerShape(18.dp))
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !showFavorites, onClick = { showFavorites = false }, label = { Text("Semua lagu") })
                    FilterChip(selected = showFavorites, onClick = { showFavorites = true }, label = { Text("Favorit") })
                }
                Spacer(Modifier.height(12.dp))
            }
            if (!permissionGranted) {
                item { Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF211B30))) {
                    Column(Modifier.padding(20.dp)) {
                        Text("Izinkan akses musik", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("DovyaL Music perlu izin untuk menampilkan lagu audio di perangkat.", color = Color(0xFFBEB7CC))
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onRequestPermission) { Text("Berikan izin") }
                    }
                } }
            } else if (filtered.isEmpty()) {
                item { Box(Modifier.fillMaxWidth().padding(vertical = 36.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.LibraryMusic, null, tint = Color(0xFF9E91BC), modifier = Modifier.size(42.dp))
                        Spacer(Modifier.height(10.dp))
                        Text(if (showFavorites && favorites.isEmpty()) "Belum ada lagu favorit" else if (songs.isEmpty()) "Belum ada lagu di perangkat" else "Lagu tidak ditemukan", color = Color(0xFFBEB7CC))
                    }
                } }
            } else {
                item { Text(filtered.size.toString() + " lagu tersedia", color = Color(0xFFAAA2BA), fontSize = 12.sp) }
                items(filtered, key = { it.id }) { song ->
                    val realIndex = songs.indexOf(song)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF292238)).clickable { onPlay(realIndex) }, contentAlignment = Alignment.Center) { Icon(Icons.Default.MusicNote, null, tint = Color(0xFFC9B8FF)) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f).clickable { onPlay(realIndex) }) {
                            Text(song.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                            Text(song.artist, color = Color(0xFFAAA2BA), fontSize = 12.sp, maxLines = 1)
                        }
                        IconButton(onClick = { onFavorite(song) }) { Icon(if (song.id in favorites) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null, tint = if (song.id in favorites) Color(0xFFFF91B5) else Color(0xFFAAA2BA)) }
                        IconButton(onClick = { onPlay(realIndex) }) { Icon(Icons.Default.PlayCircle, null, tint = Color(0xFFB9A4FF), modifier = Modifier.size(27.dp)) }
                    }
                    HorizontalDivider(color = Color(0xFF292533))
                }
            }
        }
    }
}
