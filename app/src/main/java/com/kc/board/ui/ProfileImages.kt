package com.kc.board.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.profile.PlayerNickname
import com.kc.board.shared.table.TableGame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

internal fun profilePrefs(context: Context) = context.getSharedPreferences("kboard.settings", Context.MODE_PRIVATE)
fun readPlayerName(context: Context): String =
    PlayerNickname.saved(profilePrefs(context).getString("nickname", null))
fun readPlayerAvatar(context: Context): String = profilePrefs(context).getString("avatar", "p0") ?: "p0"
fun soundVolume(context: Context): Float = profilePrefs(context).getFloat("volume", .7f).coerceIn(0f, 1f)

/**
 * AVATAR, BOARD and PAGE keep their original names because prefs keys and file names derive from
 * them. BOARD is now the shared “通用背景”; each game also has its own slot.
 * The aspect of felt (card table) slots is only a placeholder: see [slotAspect].
 */
internal enum class ImageSlot(val title: String, val aspect: Float, val game: TableGame? = null) {
    AVATAR("头像", 1f), BOARD("通用背景", 1f), PAGE("页面背景", .6f),
    GOMOKU("五子棋", 1f, TableGame.GOMOKU),
    XIANGQI("中国象棋", XIANGQI_RATIO, TableGame.XIANGQI),
    LUDO("飞行棋", 1f, TableGame.LUDO),
    BLACKJACK("21点", 1.5f, TableGame.BLACKJACK),
    ZHAJINHUA("炸金花", 1.5f, TableGame.ZHAJINHUA),
    DOUDIZHU("斗地主", 1.5f, TableGame.DOUDIZHU),
    HOLDEM("德州扑克", 1.5f, TableGame.HOLDEM);
    val key get() = "image." + name
    val aspectKey get() = "aspect." + name
    /** What the slot is called in dialogs and notices: “斗地主背景”, “通用背景”, “头像”. */
    val label get() = if (game != null) title + "背景" else title
    /** Card tables draw the image on felt, whose shape follows the screen. */
    val isFelt get() = game != null && game.isDeal
}

internal fun readFeltAspect(context: Context, slot: ImageSlot): Float? {
    val prefs = profilePrefs(context)
    return validStoredAspect(if (prefs.contains(slot.aspectKey)) runCatching { prefs.getFloat(slot.aspectKey, 0f) }.getOrNull() else null)
}

internal fun saveFeltAspect(context: Context, slot: ImageSlot, aspect: Float) {
    val valid = validStoredAspect(aspect) ?: return
    if (shouldStoreFeltAspect(readFeltAspect(context, slot), valid)) profilePrefs(context).edit().putFloat(slot.aspectKey, valid).apply()
}

@Composable
internal fun savedString(key: String, fallback: String): String {
    val prefs = profilePrefs(LocalContext.current)
    var result by remember(prefs, key) { mutableStateOf(prefs.getString(key, fallback) ?: fallback) }
    DisposableEffect(prefs, key) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == key) result = prefs.getString(key, fallback) ?: fallback
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        result = prefs.getString(key, fallback) ?: fallback
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return result
}

internal fun loadChosenImage(context: Context, uri: Uri, maxSide: Int = 1700): Bitmap? {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight).toLong() > maxSide.toLong() * sample * 3 / 2) sample *= 2
    val decoded = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    val largest = max(decoded.width, decoded.height)
    val bitmap = if (largest <= maxSide) decoded else {
        val scale = maxSide.toFloat() / largest
        Bitmap.createScaledBitmap(decoded, max(1, (decoded.width * scale).roundToInt()),
            max(1, (decoded.height * scale).roundToInt()), true).also { if (it !== decoded) decoded.recycle() }
    }
    val orientation = if (Build.VERSION.SDK_INT >= 24) runCatching {
        resolver.openInputStream(uri)?.use {
            android.media.ExifInterface(it).getAttributeInt("Orientation", 1)
        }
    }.getOrNull() ?: 1 else runCatching {
        val column = android.provider.MediaStore.Images.ImageColumns.ORIENTATION
        val degrees = resolver.query(uri, arrayOf(column), null, null, null)?.use {
            if (it.moveToFirst()) it.getInt(0) else 0
        } ?: 0
        when (degrees) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 }
    }.getOrDefault(1)
    val matrix = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f); postScale(-1f, 1f) }
            8 -> setRotate(-90f)
        }
    }
    return if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

internal fun cropBox(w: Int, h: Int, aspect: Float, zoom: Float, x: Float, y: Float): Rect {
    val baseW = minOf(w.toFloat(), h * aspect)
    val width = floor(baseW / zoom.coerceIn(1f, 4f)).toInt().coerceIn(1, w)
    val height = (width / aspect).roundToInt().coerceIn(1, h)
    val left = ((w - width) * x.coerceIn(0f, 1f)).roundToInt()
    val top = ((h - height) * y.coerceIn(0f, 1f)).roundToInt()
    return Rect(left, top, left + width, top + height)
}

private fun avatarBytes(bitmap: Bitmap): ByteArray {
    for (side in listOf(64, 48, 32)) {
        val square = Bitmap.createScaledBitmap(bitmap, side, side, true)
        for (quality in listOf(86, 71, 56)) {
            val stream = ByteArrayOutputStream()
            check(square.compress(Bitmap.CompressFormat.JPEG, quality, stream))
            if (stream.size() <= 4096 || side == 32 && stream.size() <= 8192) return stream.toByteArray()
        }
    }
    throw java.io.IOException("头像无法压缩")
}

private fun legacyBackground(context: Context, slot: ImageSlot) =
    AtomicFile(File(context.filesDir, "board-art/" + slot.name.lowercase() + ".jpg"))

internal fun saveCroppedImage(context: Context, slot: ImageSlot, bitmap: Bitmap, crop: Rect,
                             original: Bitmap = bitmap,
                             recipe: PhotoRecipe = PhotoRecipe.initial(slot, slot.aspect),
                             reuseSource: File? = null) {
    val prefs = profilePrefs(context)
    val previous = prefs.getString(slot.key, null)
    val version = java.util.UUID.randomUUID().toString()
    val master = imageAsset(context, slot, version, true)
    val display = imageAsset(context, slot, version, false)
    master.parentFile?.mkdirs()
    fun jpeg(file: File, data: Bitmap, quality: Int) = file.outputStream().use {
        check(data.compress(Bitmap.CompressFormat.JPEG, quality, it)); it.fd.sync()
    }
    try {
        if (reuseSource != null && reuseSource.isFile) reuseSource.copyTo(master)
        else jpeg(master, renderPhoto(original, Rect(0, 0, original.width, original.height), 1700, PhotoLook(), false), 95)
        val out = renderPhoto(bitmap, crop, if (slot == ImageSlot.AVATAR) 64 else 1440, recipe.look, slot == ImageSlot.AVATAR)
        val editor = prefs.edit().putString(slot.key, version).putString("recipe." + slot.name, recipe.encode())
        if (slot == ImageSlot.AVATAR) editor.putString("avatar", "j" + Base64.encodeToString(avatarBytes(out), Base64.NO_WRAP))
        else jpeg(display, out, 89)
        check(editor.commit())
    } catch (e: Exception) {
        master.delete(); display.delete()
        throw e
    }
    if (previous != null && previous != version) {
        runCatching { imageAsset(context, slot, previous, true).delete(); imageAsset(context, slot, previous, false).delete() }
    }
    legacyBackground(context, slot).delete()
    dropStaleAssets(context, slot, version)
}

/** Files of [slot] left behind by an interrupted save or a failed delete; only [current] is kept. */
internal fun staleAssetNames(names: List<String>, slot: ImageSlot, current: String?): List<String> {
    val pattern = Regex("^" + slot.name.lowercase() + "-([a-f0-9-]{36})(-source)?\\.jpg$")
    return names.filter { name -> pattern.find(name)?.groupValues?.get(1)?.let { it != current } == true }
}

private fun dropStaleAssets(context: Context, slot: ImageSlot, current: String?) {
    val dir = File(context.filesDir, "board-art")
    val names = dir.list()?.toList() ?: return
    for (name in staleAssetNames(names, slot, current)) runCatching { File(dir, name).delete() }
}

internal fun removeBackground(context: Context, slot: ImageSlot) {
    val prefs = profilePrefs(context)
    val previous = prefs.getString(slot.key, null)
    prefs.edit().remove(slot.key).remove("recipe." + slot.name).apply()
    if (previous != null) runCatching {
        imageAsset(context, slot, previous, true).delete()
        imageAsset(context, slot, previous, false).delete()
    }
    legacyBackground(context, slot).delete()
    dropStaleAssets(context, slot, null)
}

private data class Stamp(val character: String, val ground: Long, val ink: Long)
private val stamps = listOf(
    Stamp("竹", 0xFF254E40, 0xFFE0EBD2), Stamp("月", 0xFF3C425E, 0xFFF3E6C5),
    Stamp("山", 0xFF6D4539, 0xFFFFE3C2), Stamp("川", 0xFF345669, 0xFFD6EDF1),
    Stamp("鹤", 0xFF674153, 0xFFF6DBDC), Stamp("松", 0xFF455735, 0xFFE4EBCE),
    Stamp("云", 0xFF586373, 0xFFF0F1E9), Stamp("星", 0xFF654F2F, 0xFFFFE6AD)
)

private fun decodeAvatar(value: String): Bitmap? = runCatching {
    if (!value.startsWith('j') || value.length !in 2..10925) return null
    val bytes = Base64.decode(value.substring(1), Base64.NO_WRAP)
    if (bytes.size !in 1..8192) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..64 || bounds.outHeight !in 1..64 || bounds.outMimeType != "image/jpeg") return null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

@Composable
fun MemberAvatar(value: String, size: Dp) {
    val stamp = stamps.getOrElse(value.removePrefix("p").toIntOrNull() ?: 0) { stamps[0] }
    val bitmap = remember(value) { decodeAvatar(value)?.asImageBitmap() }
    // A faint ring keeps the circle readable on cards whose colour is close to the stamp's ground.
    val ring = MaterialTheme.colorScheme.onSurface.copy(alpha = .18f)
    Box(Modifier.size(size).clip(CircleShape).background(Color(stamp.ground)).border(1.dp, ring, CircleShape),
        contentAlignment = Alignment.Center) {
        if (bitmap == null) Text(stamp.character, color = Color(stamp.ink), fontFamily = FontFamily.Serif, fontSize = (size.value * .52f).sp, maxLines = 1)
        else Image(bitmap, "自定义头像", Modifier.size(size), contentScale = ContentScale.Crop)
    }
}

@Composable
fun ProfileAvatar(size: Dp) = MemberAvatar(savedString("avatar", "p0"), size)

@Composable
private fun PhotoBackdrop(slot: ImageSlot, modifier: Modifier) {
    val context = LocalContext.current
    val revision = savedString(slot.key, "")
    val bitmap by produceState<Bitmap?>(null, slot, revision, context) {
        value = if (revision.isBlank()) null else withContext(Dispatchers.IO) {
            runCatching {
                val file = imageAsset(context, slot, revision, false)
                if (file.exists()) BitmapFactory.decodeFile(file.path)
                else legacyBackground(context, slot).openRead().use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
    }
    bitmap?.let { Image(it.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop, alpha = remember(revision, slot) { PhotoRecipe.read(context, slot, slot.aspect).look.opacity }) }
}

@Composable fun BoardBackdrop(modifier: Modifier = Modifier) = PhotoBackdrop(ImageSlot.BOARD, modifier)

/** Background of one game: its own image, else the shared “通用背景”, else nothing. */
@Composable
internal fun GameBackdrop(game: TableGame, modifier: Modifier = Modifier) {
    val own = slotForGame(game)
    val ownSet = savedString(own.key, "").isNotEmpty()
    val generalSet = savedString(ImageSlot.BOARD.key, "").isNotEmpty()
    val slot = resolveBackgroundSlot(own) { if (it == own) ownSet else generalSet } ?: return
    PhotoBackdrop(slot, modifier)
}

/** Small preview of a saved background, shaped like the stored image. */
@Composable
internal fun SlotThumbnail(slot: ImageSlot, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val revision = savedString(slot.key, "")
    val bitmap by produceState<Bitmap?>(null, slot, revision, context) {
        value = if (revision.isBlank()) null else withContext(Dispatchers.IO) {
            runCatching {
                val file = imageAsset(context, slot, revision, false)
                if (file.exists()) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, bounds)
                    var sample = 1
                    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 240) sample *= 2
                    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                } else null
            }.getOrNull()
        }
    }
    bitmap?.let {
        Image(it.asImageBitmap(), slot.title + "背景缩略图",
            modifier.aspectRatio((it.width.toFloat() / it.height.coerceAtLeast(1)).coerceIn(.3f, 3f)),
            contentScale = ContentScale.Crop)
    }
}
@Composable fun PageBackdrop(modifier: Modifier = Modifier) = PhotoBackdrop(ImageSlot.PAGE, modifier)
