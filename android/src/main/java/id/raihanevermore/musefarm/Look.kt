package id.raihanevermore.musefarm

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

internal var darkMode by mutableStateOf(true)

internal fun chooseTheme(prefs: SharedPreferences, dark: Boolean) {
    darkMode = dark
    prefs.edit().putBoolean("dark", dark).apply()
}

/** Kuning hanya untuk hal yang menunggu pemilik akun. */
internal val call = Color(0xFFFFC53D)
internal val onCall = Color(0xFF241800)

/** Bingkai di luar lembar isi mengikuti tema: hitam atau putih. */
internal val shell get() = if (darkMode) Color.Black else Color.White
internal val shellText get() = if (darkMode) Color.White else Color(0xFF101014)
internal val shellCard get() = if (darkMode) Color(0xFF17171C) else Color(0xFFEDEDF2)
internal val shellInk get() = if (darkMode) Color(0xFF9A9AA6) else Color(0xFF5C5C68)
internal val brand = Color(0xFF2F8CFF)

internal fun themeColors(night: Boolean) = if (night) darkColorScheme(
    primary = Color(0xFF4DA3FF), onPrimary = Color(0xFF00132B), secondary = Color(0xFF4DA3FF),
    primaryContainer = Color(0xFF10294A), onPrimaryContainer = Color(0xFFE6F1FF),
    secondaryContainer = Color(0xFF10294A), onSecondaryContainer = Color(0xFFE6F1FF),
    background = Color(0xFF0A0A0C), onBackground = Color(0xFFF2F2F5),
    surface = Color(0xFF141418), onSurface = Color(0xFFF2F2F5), onSurfaceVariant = Color(0xFF9A9AA6),
    surfaceVariant = Color(0xFF202027), surfaceContainerLow = Color(0xFF141418), surfaceContainer = Color(0xFF141418),
    surfaceContainerHigh = Color(0xFF1A1A20), surfaceContainerHighest = Color(0xFF202027),
    outline = Color(0xFF6C6C78), outlineVariant = Color(0xFF2A2A33), error = Color(0xFFFF8A94))
else lightColorScheme(
    primary = Color(0xFF0A66E8), onPrimary = Color.White, secondary = Color(0xFF0A66E8),
    primaryContainer = Color(0xFFDCEBFF), onPrimaryContainer = Color(0xFF06121F),
    secondaryContainer = Color(0xFFDCEBFF), onSecondaryContainer = Color(0xFF06121F),
    background = Color(0xFFF4F4F6), onBackground = Color(0xFF101014),
    surface = Color.White, onSurface = Color(0xFF101014), onSurfaceVariant = Color(0xFF5C5C68),
    surfaceVariant = Color(0xFFE9E9EE), surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE9E9EE),
    outlineVariant = Color(0xFFDEDEE5), error = Color(0xFFB3263F))

/** Seluruh tampilan sedikit dirapatkan; ukuran huruf pilihan pemilik HP tetap dipakai. */
internal const val COMPACT = .9f

internal val lettering = Typography().run {
    copy(headlineSmall = headlineSmall.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.4).sp),
        titleLarge = titleLarge.copy(fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.4).sp),
        titleMedium = titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.2).sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.Bold))
}
internal val corners = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp))

private val roomsLight = listOf(0xFFB9D5F3, 0xFFD4C5F1, 0xFFAEE2C5, 0xFFFFC7A0, 0xFFA8DFE2, 0xFFFADD83, 0xFFF8BFD0)
private val roomsDark = listOf(0xFF28496C, 0xFF46396D, 0xFF1D5B45, 0xFF76401F, 0xFF1B575D, 0xFF675013, 0xFF6D324A)

@Composable
internal fun night() = MaterialTheme.colorScheme.background.luminance() < .5f

/** Warna kamar menurut urutan akun, supaya kamar yang berdekatan tidak sewarna. */
@Composable
internal fun roomColor(id: String): Color {
    val prefs = LocalContext.current.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    val order = remember(id) { prefs.getStringSet("ids", emptySet()).orEmpty().sortedBy { prefs.getString(it, "") }.indexOf(id) }
    val rooms = if (night()) roomsDark else roomsLight
    return Color(rooms[Math.floorMod(if (order >= 0) order else id.hashCode(), rooms.size)])
}

/** Wajah akun; cincin di sekelilingnya menunjukkan sisa kuota. */
@Composable
fun AccountAvatar(a: Account, unread: Boolean = false, size: Dp = 44.dp, around: Color = MaterialTheme.colorScheme.background) {
    val c = MaterialTheme.colorScheme
    val prefs = LocalContext.current.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    val saved = avatars[a.id] ?: prefs.getString("avatar-${a.id}", null)
    val photo = remember(saved) { dataImage(saved) }
    var filled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { filled = true }
    val left by animateFloatAsState(if (filled) (a.percent ?: 0) / 100f else 0f, tween(900, easing = EaseOutCubic), label = "Kuota")
    val ring = if ((a.percent ?: 100) <= 20) (if (night()) Color(0xFFFFB088) else Color(0xFFA02C05)) else c.onBackground
    val line = if (size > 60.dp) 4.dp else 3.dp
    Box(Modifier.size(size)) {
        Box(Modifier.fillMaxSize().drawBehind {
            val w = line.toPx()
            val area = Size(this.size.width - w, this.size.height - w)
            drawArc(ring.copy(alpha = .2f), 0f, 360f, false, Offset(w / 2, w / 2), area, style = Stroke(w))
            if (left > 0f) drawArc(ring, -90f, 360f * left, false, Offset(w / 2, w / 2), area, style = Stroke(w, cap = StrokeCap.Round))
        }.padding(line * 2).clip(CircleShape).background(roomColor(a.id)), contentAlignment = Alignment.Center) {
            if (photo != null) Image(photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Text(a.name.split(Regex("\\s+")).take(2).joinToString("") { it.take(1) }.uppercase(),
                color = c.onBackground, fontSize = (size.value * .3f).sp, fontWeight = FontWeight.ExtraBold)
        }
        if (a.percent != null) Box(Modifier.align(Alignment.BottomEnd).size(size * .24f)
            .background(around, CircleShape).padding(2.dp).background(Color(0xFF1F9D76), CircleShape))
        if (unread) Badge(Modifier.align(Alignment.TopEnd).semantics { contentDescription = "Balasan belum dibaca" },
            containerColor = call, contentColor = onCall)
    }
}

/** Naik-turun pelan untuk akun yang sedang bekerja atau punya balasan baru. */
@Composable
internal fun Modifier.bob(): Modifier {
    val y = rememberInfiniteTransition(label = "Kerja").animateFloat(0f, -5f,
        infiniteRepeatable(tween(750, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Naik turun")
    return graphicsLayer { translationY = y.value.dp.toPx() }
}

/** Mengetuk pelan agar terlihat bahwa Muse menunggu jawaban. */
@Composable
internal fun Modifier.knock(): Modifier {
    val turn = rememberInfiniteTransition(label = "Menunggu").animateFloat(0f, 0f, infiniteRepeatable(keyframes {
        durationMillis = 2600
        0f at 1900
        -8f at 2050
        8f at 2220
        -8f at 2390
        0f at 2600
    }), label = "Ketuk")
    return graphicsLayer { rotationZ = turn.value }
}

@Composable
internal fun Dots(color: Color = MaterialTheme.colorScheme.primary) {
    val move = rememberInfiniteTransition(label = "Menulis")
    Row(Modifier.padding(vertical = 5.dp).semantics { contentDescription = "Sedang menulis" },
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(3) { n ->
            val y = move.animateFloat(0f, 0f, infiniteRepeatable(keyframes {
                durationMillis = 1100
                0f at n * 150
                -5f at n * 150 + 250
                0f at n * 150 + 500
            }), label = "Titik $n")
            Box(Modifier.graphicsLayer { translationY = y.value.dp.toPx() }.size(8.dp).background(color, CircleShape))
        }
    }
}

/** Masuk berurutan satu kali saat layar dibuka. */
@Composable
internal fun Modifier.rise(index: Int): Modifier {
    // Baris yang digulir kembali ke layar tidak mengulang geraknya.
    var seen by rememberSaveable { mutableStateOf(false) }
    val shown = remember { Animatable(if (seen) 1f else 0f) }
    LaunchedEffect(Unit) {
        seen = true
        shown.animateTo(1f, tween(380, if (index < 7) index * 45 else 0, EaseOutQuint))
    }
    return graphicsLayer {
        alpha = shown.value
        translationY = (1f - shown.value) * 22.dp.toPx()
    }
}

/** Satu kelompok pengaturan. */
@Composable
internal fun Section(title: String, index: Int, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.rise(index).fillMaxWidth().padding(bottom = 12.dp), shape = corners.large) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun ThemePicker(prefs: SharedPreferences, night: Boolean) {
    val c = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Terang" to false, "Hitam" to true).forEach { (label, dark) ->
            val picked = night == dark
            val edge by animateColorAsState(if (picked) c.primary else c.outlineVariant)
            Column(Modifier.weight(1f).clip(corners.medium).border(if (picked) 2.dp else 1.dp, edge, corners.medium)
                .selectableTheme(picked) { chooseTheme(prefs, dark) }
                .padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(Modifier.fillMaxWidth().height(48.dp).clip(corners.small)) {
                    drawRect(themeColors(dark).background)
                    drawRect(if (dark) Color.Black else Color.White, size = Size(size.width, size.height * .28f))
                    drawCircle(brand, 9.dp.toPx(), Offset(size.width / 2, size.height * .66f))
                }
                Text(label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private fun Modifier.selectableTheme(picked: Boolean, choose: () -> Unit) =
    semantics { selected = picked }.clickable(role = Role.RadioButton, onClick = choose)

/** Ikon garis yang sama dengan versi Windows. */
private fun line(path: String) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()

internal val tabIcons by lazy {
    listOf(
        "M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z",
        "M21 11.5c0 5-4 8.5-9 8.5a10 10 0 0 1-4-.8L3 21l1.5-5A8 8 0 0 1 3 11.5C3 6.8 7 3 12 3s9 3.8 9 8.5ZM8 10h8m-8 4h5",
        "M15 21v-2a5 5 0 0 0-5-5H7a5 5 0 0 0-5 5v2m10-14a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0Zm4-3a3.5 3.5 0 0 1 0 6.5M18 14a5 5 0 0 1 4 5v2",
        "M11 3c0 6-3 9-9 9 6 0 9 3 9 9 0-6 3-9 9-9-6 0-9-3-9-9Zm8-1v5m-2.5-2.5h5M20 17v4m-2-2h4",
        "M6 5H5a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-1M8 2h8v5H8zm0 12 3 3 5-6",
        "M10 2h4l.6 2.5 2 .9 2.4-1.2 2.8 3-1.3 2.2.9 2.1 2 .5v3l-2.5.6-.8 1.7.9 2.2-2.7 2.2-2.4-1.3-1.9.7-.5 2h-3.7l-.6-2.4-2-.8-2.3 1.2-2.6-2.8L3.6 16l-.8-2L1 13.5V10l2.2-.6.9-2L3 5.3 6 3l2.2 1.4 1.4-.5ZM16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z",
        "M3 11 12 3l9 8M5 9.5V21h5v-6h4v6h5V9.5").map(::line)
}
