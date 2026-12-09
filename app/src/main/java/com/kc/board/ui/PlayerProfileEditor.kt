package com.kc.board.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.profile.PlayerNickname
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** What the profile and background blocks of the settings page need from the shared photo picker and cropper. */
internal class ImageEditor(
    val choose: (ImageSlot) -> Unit,
    val edit: (ImageSlot) -> Unit,
    val notice: (String, Boolean) -> Unit,
    val message: String,
    val nearProfile: Boolean,
)

/**
 * Owns the image picker, the crop/adjust dialog and the last notice, and hands [content] the means to start
 * them; the profile block and the background block live in different cards but share this one picker.
 */
@Composable
internal fun WithImageEditor(content: @Composable (ImageEditor) -> Unit) {
    val context = LocalContext.current
    var slotName by rememberSaveable { mutableStateOf(ImageSlot.AVATAR.name) }
    var uri by rememberSaveable { mutableStateOf<String?>(null) }
    var editingStored by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf("") }
    // Notices appear next to what they are about: the profile block or the background block.
    var messageNearProfile by rememberSaveable { mutableStateOf(true) }
    fun notice(text: String, profile: Boolean) { message = text; messageNearProfile = profile }
    val slot = ImageSlot.valueOf(slotName)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { chosen ->
        if (chosen != null) { message = ""; editingStored = false; uri = chosen.toString() }
    }
    fun choose(target: ImageSlot) {
        slotName = target.name
        try { picker.launch(arrayOf("image/*")) } catch (_: android.content.ActivityNotFoundException) { notice("未找到图片选择器", target == ImageSlot.AVATAR) }
    }
    fun edit(target: ImageSlot) {
        val source = editorSource(context, target) ?: return
        slotName = target.name; editingStored = true; uri = Uri.fromFile(source).toString()
    }
    content(ImageEditor(::choose, ::edit, ::notice, message, messageNearProfile))
    uri?.let { source ->
        CropProfilePhoto(source, slot, editingStored, { uri = null }) { ok ->
            uri = null
            notice(if (ok) slot.label + "已保存" else "图片读取或写入失败，请换一张图片重试", slot == ImageSlot.AVATAR)
        }
    }
}

/** Nickname, the eight preset portraits and the photo portrait. */
@Composable
internal fun ProfileFields(editor: ImageEditor) {
    val context = LocalContext.current
    val prefs = remember(context) { profilePrefs(context) }
    var name by rememberSaveable { mutableStateOf(readPlayerName(context)) }
    val selected = savedString("avatar", "p0")
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        // Save stays greyed out until the nickname actually differs from the stored one.
        var storedName by remember { mutableStateOf(readPlayerName(context)) }
        val changed = PlayerNickname.saved(name) != storedName
        OutlinedTextField(
            value = name,
            onValueChange = { name = PlayerNickname.input(it) },
            label = { Text("昵称") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                TextButton(enabled = changed, onClick = {
                    name = PlayerNickname.saved(name)
                    storedName = name
                    prefs.edit().putString("nickname", name).apply()
                    editor.notice("昵称已保存", true)
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("保存") }
            }
        )
        val names = listOf("青竹", "明月", "远山", "长川", "白鹤", "山松", "浮云", "夜星")
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 4,
            horizontalArrangement = Arrangement.SpaceEvenly, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            names.forEachIndexed { i, label ->
                val id = "p" + i
                val selectedBorder = if (selected == id) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier
                Box(Modifier.size(50.dp).clip(CircleShape).then(selectedBorder)
                    .selectable(selected = selected == id, role = Role.RadioButton) {
                        prefs.edit().putString("avatar", id).apply(); editor.notice("", true)
                    }.semantics { contentDescription = label + "头像" }, contentAlignment = Alignment.Center) {
                    MemberAvatar(id, 38.dp)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // The photo, when it is the portrait in use, is marked like a chosen preset.
            val photoBorder = if (selected.startsWith('j')) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier
            Box(Modifier.size(50.dp).then(photoBorder), contentAlignment = Alignment.Center) { ProfileAvatar(42.dp) }
            OutlinedButton(onClick = { editor.choose(ImageSlot.AVATAR) }) { Text("选择图片") }
            if (savedString(ImageSlot.AVATAR.key, "").isNotBlank())
                TextButton(onClick = { editor.edit(ImageSlot.AVATAR) }) { Text("编辑图片") }
        }
        if (editor.message.isNotEmpty() && editor.nearProfile) Notice(editor.message)
    }
}

/** The page and board backgrounds, then one per game behind a "按游戏设置" fold. */
@Composable
internal fun BackgroundFields(editor: ImageEditor) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        for (target in listOf(ImageSlot.BOARD, ImageSlot.PAGE)) {
            BackgroundRow(target, { editor.choose(target) }, { editor.edit(target) }) {
                removeBackground(context, target); editor.notice(target.label + "已移除", false)
            }
        }
        var gamesOpen by rememberSaveable { mutableStateOf(false) }
        val customCount = gameSlots.count { savedString(it.key, "").isNotEmpty() }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = gamesOpen, role = Role.Button) { gamesOpen = !gamesOpen },
            verticalAlignment = Alignment.CenterVertically) {
            Text("按游戏设置", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(if (customCount == 0) "未单独设置" else "已单独设置 $customCount 个", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (gamesOpen) "  收起" else "  展开", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Text("没有单独设置的游戏会使用通用背景", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (gamesOpen) Column(Modifier.fillMaxWidth().padding(start = 12.dp)) {
            for (target in gameSlots) {
                BackgroundRow(target, { editor.choose(target) }, { editor.edit(target) }) {
                    removeBackground(context, target); editor.notice(target.label + "已移除", false)
                }
            }
        }
        if (editor.message.isNotEmpty() && !editor.nearProfile) Notice(editor.message)
        Spacer(Modifier.height(6.dp))
    }
}

/** How many of the background slots hold a picture, for the summary on the folded row. */
@Composable
internal fun backgroundCount(): Int =
    (listOf(ImageSlot.BOARD, ImageSlot.PAGE) + gameSlots).count { savedString(it.key, "").isNotEmpty() }

/** The master volume slider. */
@Composable
internal fun VolumeRow() {
    val context = LocalContext.current
    val prefs = remember(context) { profilePrefs(context) }
    var volume by remember { mutableFloatStateOf(soundVolume(context)) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("音量", color = KBoardColors.ink, fontSize = 15.sp)
        SlimSlider(
            value = volume, onValueChange = { volume = it },
            onValueChangeFinished = { prefs.edit().putFloat("volume", volume).apply() },
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = "主音量" }
        )
        Text((volume * 100).roundToInt().toString() + "%", color = KBoardColors.mutedInk, fontSize = 13.sp,
            modifier = Modifier.widthIn(min = 38.dp))
    }
}

@Composable
private fun Notice(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun BackgroundRow(target: ImageSlot, choose: () -> Unit, edit: () -> Unit, remove: () -> Unit) {
    val hasImage = savedString(target.key, "").isNotEmpty()
    val tight = PaddingValues(horizontal = 8.dp)
    var confirming by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(target.title, Modifier.weight(1f), maxLines = 1)
        if (hasImage && target.game != null) {
            SlotThumbnail(target, Modifier.height(32.dp).clip(RoundedCornerShape(4.dp)))
            Spacer(Modifier.width(4.dp))
        }
        if (hasImage) TextButton(onClick = edit, contentPadding = tight) { Text("编辑") }
        TextButton(onClick = choose, contentPadding = tight) { Text(if (hasImage) "更换" else "选图") }
        // Removing sits last, set apart and muted, and asks first.
        if (hasImage) TextButton(onClick = { confirming = true }, contentPadding = tight,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error.copy(alpha = .8f))) { Text("移除") }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("移除" + target.label + "？") },
        text = { Text(removalNote(target)) },
        confirmButton = { TextButton(onClick = { confirming = false; remove() },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("移除") } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("保留") } },
    )
}

private fun removalNote(target: ImageSlot): String = when {
    target.game != null -> "移除后" + target.title + "改用通用背景。裁切和调节都会清除。"
    target == ImageSlot.BOARD -> "移除后，没有单独设置背景的游戏不再显示背景图。"
    else -> "移除后页面使用主题底色。"
}

@Composable
private fun CropProfilePhoto(uri: String, slot: ImageSlot, editingStored: Boolean, cancel: () -> Unit, done: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var original by remember(uri) { mutableStateOf<Bitmap?>(null) }
    val window = LocalWindowInfo.current.containerSize
    val initial = remember(uri) {
        val aspect = slotAspect(slot, readFeltAspect(context, slot), window.width, window.height)
        if (editingStored) PhotoRecipe.read(context, slot, aspect) else PhotoRecipe.initial(slot, aspect)
    }
    val aspect = initial.aspect
    var adjustments by rememberSaveable(uri) { mutableStateOf(false) }
    var brightness by rememberSaveable(uri) { mutableFloatStateOf(initial.look.brightness) }
    var contrast by rememberSaveable(uri) { mutableFloatStateOf(initial.look.contrast) }
    var saturation by rememberSaveable(uri) { mutableFloatStateOf(initial.look.saturation) }
    var blur by rememberSaveable(uri) { mutableFloatStateOf(initial.look.blur) }
    var opacity by rememberSaveable(uri) { mutableFloatStateOf(initial.look.opacity) }
    val look = PhotoLook(brightness, contrast, saturation, blur, opacity)
    var rotation by rememberSaveable(uri) { mutableIntStateOf(initial.rotation) }
    var zoom by rememberSaveable(uri, rotation) { mutableFloatStateOf(initial.zoom) }
    var focusX by rememberSaveable(uri, rotation) { mutableFloatStateOf(initial.x) }
    var focusY by rememberSaveable(uri, rotation) { mutableFloatStateOf(initial.y) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(uri) {
        original = withContext(Dispatchers.IO) { runCatching { loadChosenImage(context, Uri.parse(uri)) }.getOrNull() }
        if (original == null) done(false)
    }
    var rotated by remember(original, rotation) { mutableStateOf<Bitmap?>(if (rotation == 0) original else null) }
    LaunchedEffect(original, rotation) {
        rotated = original?.let {
            if (rotation == 0) it else withContext(Dispatchers.Default) {
                Bitmap.createBitmap(it, 0, 0, it.width, it.height, Matrix().apply { setRotate(rotation * 90f) }, true)
            }
        }
    }
    val image = rotated
    val goBack: () -> Unit = {
        if (!busy) {
            if (adjustments) adjustments = false else cancel()
        }
    }
    AlertDialog(
        onDismissRequest = goBack, title = { Text((if (adjustments) "调节" else "裁切") + slot.label) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                if (image == null) CircularProgressIndicator()
                else if (adjustments) {
                    val preview by produceState<Bitmap?>(null, image, look, zoom, focusX, focusY) {
                        kotlinx.coroutines.delay(35)
                        val area = cropBox(image.width, image.height, aspect, zoom, focusX, focusY)
                        value = withContext(Dispatchers.Default) { renderPhoto(image, area, 280, look, slot == ImageSlot.AVATAR) }
                    }
                    val shape = if (slot == ImageSlot.AVATAR) CircleShape else RoundedCornerShape(10.dp)
                    val ground = when {
                        slot.isFelt -> Color(0xff0d3b2c)
                        slot == ImageSlot.PAGE || slot == ImageSlot.AVATAR -> MaterialTheme.colorScheme.background
                        else -> Color(0xffeddfbf)
                    }
                    Box(Modifier.widthIn(max = previewWidth(aspect, 165f, 200f).dp).fillMaxWidth()
                        .aspectRatio(aspect).clip(shape).background(ground)) {
                        preview?.let { Image(it.asImageBitmap(), "调节预览", Modifier.fillMaxSize(),
                            alpha = if (slot == ImageSlot.AVATAR) 1f else opacity) }
                    }
                    LookSlider("明度", brightness, .4f..1.6f) { brightness = it }
                    LookSlider("对比度", contrast, .4f..1.8f) { contrast = it }
                    LookSlider("饱和度", saturation, 0f..2f) { saturation = it }
                    LookSlider("模糊", blur, 0f..12f) { blur = it }
                    // A portrait is always drawn solid, so it has no opacity to set.
                    if (slot != ImageSlot.AVATAR) LookSlider("不透明度", opacity, 0f..1f) { opacity = it }
                    val plain = PhotoLook(opacity = defaultOpacity(slot))
                    TextButton(enabled = look != plain, onClick = {
                        brightness = plain.brightness; contrast = plain.contrast; saturation = plain.saturation
                        blur = plain.blur; opacity = plain.opacity
                    }) { Text("恢复默认") }
                } else {
                    val bitmap = remember(image) { image.asImageBitmap() }
                    val shape = if (slot == ImageSlot.AVATAR) CircleShape else RoundedCornerShape(12.dp)
                    Canvas(Modifier.widthIn(max = previewWidth(aspect, 240f, 300f).dp)
                        .fillMaxWidth().aspectRatio(aspect).clip(shape)
                        .semantics { contentDescription = "裁切预览，拖动可移动图片" }
                        .pointerInput(image, slot) {
                            detectTransformGestures { _, pan, scale, _ ->
                                zoom = (zoom * scale).coerceIn(1f, 4f)
                                val area = cropBox(image.width, image.height, aspect, zoom, focusX, focusY)
                                if (image.width > area.width() && size.width > 0)
                                    focusX = (focusX - pan.x * area.width() / (size.width.toFloat() * (image.width - area.width()))).coerceIn(0f, 1f)
                                if (image.height > area.height() && size.height > 0)
                                    focusY = (focusY - pan.y * area.height() / (size.height.toFloat() * (image.height - area.height()))).coerceIn(0f, 1f)
                            }
                        }) {
                        val area = cropBox(image.width, image.height, aspect, zoom, focusX, focusY)
                        drawImage(bitmap, srcOffset = IntOffset(area.left, area.top), srcSize = IntSize(area.width(), area.height()),
                            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Medium)
                    }
                    Text("拖动调整位置，双指可缩放", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("缩放", Modifier.width(40.dp), style = MaterialTheme.typography.bodySmall)
                        Text("−", style = MaterialTheme.typography.titleMedium)
                        SlimSlider(value = zoom, onValueChange = { zoom = it }, valueRange = 1f..4f,
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp).semantics { contentDescription = "缩放" })
                        Text("+", style = MaterialTheme.typography.titleMedium)
                    }
                    OutlinedButton(onClick = { rotation = (rotation + 1) % 4 }, enabled = !busy) { Text("旋转 90°") }
                }
            }
        },
        confirmButton = {
            Button(enabled = image != null && !busy, onClick = {
                val source = image ?: return@Button
                if (!adjustments) { adjustments = true; return@Button }
                val master = original ?: return@Button
                val recipe = PhotoRecipe(zoom, focusX, focusY, rotation, aspect, look)
                busy = true
                val area = cropBox(source.width, source.height, aspect, zoom, focusX, focusY)
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { saveCroppedImage(context, slot, source, area, master, recipe, if (editingStored) editorSource(context, slot) else null) }.isSuccess }
                    done(ok)
                }
            }) { Text(if (busy) "保存中…" else if (adjustments) "使用图片" else "下一步") }
        },
        dismissButton = {
            Row {
                // From the adjust step the whole edit can still be dropped in one tap.
                if (adjustments) TextButton(enabled = !busy, onClick = cancel) { Text("取消") }
                TextButton(enabled = !busy, onClick = goBack) { Text(if (adjustments) "返回裁切" else "取消") }
            }
        }
    )
}

@Composable
private fun LookSlider(label: String, value: Float, bounds: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(64.dp), style = MaterialTheme.typography.bodySmall)
        SlimSlider(value = value, onValueChange = onChange, valueRange = bounds,
            modifier = Modifier.weight(1f).semantics { contentDescription = label })
    }
}

/**
 * A quiet slider: a 4dp rounded track and a 16dp amber bead, instead of Material 3's thick track, tall bar thumb and
 * end dot, which looked heavy on the dark settings page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SlimSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, onValueChangeFinished: (() -> Unit)? = null,
) {
    val p = KBoardColors
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val colors = SliderDefaults.colors(
        thumbColor = p.amber, activeTrackColor = p.amber, inactiveTrackColor = p.divider,
    )
    Slider(
        value = value, onValueChange = onValueChange, modifier = modifier, valueRange = valueRange,
        onValueChangeFinished = onValueChangeFinished, colors = colors, interactionSource = source,
        thumb = {
            Box(Modifier.size(16.dp).shadow(2.dp, androidx.compose.foundation.shape.CircleShape)
                .background(p.amber, androidx.compose.foundation.shape.CircleShape))
        },
        track = { state ->
            SliderDefaults.Track(
                sliderState = state, modifier = Modifier.height(4.dp), colors = colors,
                drawStopIndicator = null, thumbTrackGapSize = 0.dp,
            )
        },
    )
}
