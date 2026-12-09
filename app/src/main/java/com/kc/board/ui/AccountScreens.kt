package com.kc.board.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.BuildConfig
import com.kc.board.online.AccountApi
import com.kc.board.online.AccountStore
import com.kc.board.online.AccountValidation
import com.kc.board.online.JoinValidation
import com.kc.board.online.OnlineApi
import com.kc.board.online.check
import com.kc.board.online.OnlineException
import com.kc.board.online.ServerAddress
import com.kc.board.online.OnlineUser
import com.kc.board.online.ServerConfig
import kotlinx.coroutines.launch

private fun Throwable.userMessage(): String = (this as? OnlineException)?.message ?: "操作失败，请稍后再试"

/** One text field with inline error, masked + show/hide toggle when [secret]. */
@Composable
internal fun AccountField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    hint: String? = null,
    secret: Boolean = false,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onDone: () -> Unit = {},
) {
    val p = KBoardColors
    val focus = LocalFocusManager.current
    var shown by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = (error ?: hint)?.let { text ->
            { Text(text, color = if (error != null) p.error else p.mutedInk) }
        },
        visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else keyboardType,
            imeAction = imeAction,
            autoCorrectEnabled = false,
        ),
        keyboardActions = KeyboardActions(
            onNext = { focus.moveFocus(FocusDirection.Down) },
            onDone = { focus.clearFocus(); onDone() },
        ),
        trailingIcon = if (secret) {
            {
                TextButton(onClick = { shown = !shown }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (shown) "隐藏" else "显示", color = p.jade, fontSize = 13.sp)
                }
            }
        } else null,
    )
}

@Composable
private fun SheetNote(text: String, error: Boolean = false) {
    Text(
        text,
        color = if (error) KBoardColors.error else KBoardColors.mutedInk,
        fontSize = 14.sp, lineHeight = 21.sp,
    )
}

@Composable
private fun BusyBar(busy: Boolean) {
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = KBoardColors.amber, trackColor = KBoardColors.divider)
}

/** True while a server is set; follows [ServerConfig] so screens update when it is set or cleared. */
@Composable
internal fun onlineConfigured(): Boolean {
    val context = LocalContext.current
    val version by ServerConfig.changes.collectAsState()
    return remember(version) { ServerConfig.configured(context) }
}

/**
 * Everything that needs an account opens this. With no server set it asks for one first (internet play is
 * optional); once saved, the sign-in form takes its place in the same flow.
 */
@Composable
internal fun AccountSheet(onDismiss: () -> Unit, onSignedIn: (OnlineUser) -> Unit = {}) {
    if (onlineConfigured()) SignInSheet(onDismiss, onSignedIn)
    else ServerSheet(onDismiss = onDismiss, onSaved = {})
}

/** Where internet play connects: address, optional certificate pin, a connection test, and turning it off. */
@Composable
internal fun ServerSheet(onDismiss: () -> Unit, onSaved: () -> Unit = onDismiss) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current = remember { ServerConfig.server(context) }
    var address by rememberSaveable { mutableStateOf(current?.label.orEmpty()) }
    var pin by rememberSaveable { mutableStateOf(current?.pin.orEmpty()) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val addressErr = if (submitted) ServerAddress.addressError(address) else null
    val pinErr = if (submitted) ServerAddress.pinError(pin) else null

    fun candidate(): ServerAddress? { submitted = true; return ServerAddress.parse(address, pin) }
    fun test() {
        if (busy) return
        val server = candidate() ?: return
        busy = true
        result = null
        scope.launch {
            val error = OnlineApi.check(server)
            busy = false
            result = if (error == null) true to "连接成功，可以保存" else false to error
        }
    }
    fun save() {
        if (busy) return
        val server = candidate() ?: return
        ServerConfig.setServer(context, server)
        onSaved()
    }

    StudioSheet(
        title = "联机服务器",
        onDismiss = onDismiss,
        confirm = "保存",
        onConfirm = ::save,
        confirmEnabled = !busy,
    ) {
        SheetNote("互联网联机是可选功能，需要你或朋友自己部署的弈叙服务器（见源码 server/deploy）。不设置也不影响人机、同桌、蓝牙和局域网联机。")
        BusyBar(busy)
        AccountField(
            address, { address = it; result = null }, "服务器地址", error = addressErr,
            hint = "域名或 IP，可带端口（默认 ${ServerAddress.DEFAULT_PORT}），例如 kboard.example.com:8443",
            keyboardType = KeyboardType.Uri, enabled = !busy,
        )
        AccountField(
            pin, { pin = it; result = null }, "证书指纹（可选）", error = pinErr,
            hint = "自签证书填 install.sh 打印的指纹；正规 CA 证书留空",
            keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done, enabled = !busy, onDone = ::save,
        )
        result?.let { (ok, text) -> SheetNote(text, error = !ok) }
        if (current != null) SheetNote("更换或关闭服务器会退出当前联网账号。")
        SheetLink("测试连接", ::test)
        if (current != null) SheetLink("关闭互联网联机") { ServerConfig.setServer(context, null); onDismiss() }
        Spacer(Modifier.height(4.dp))
    }
}

/** Join the server with its invite code and a nickname, or take an existing identity over with its identity code. */
@Composable
private fun SignInSheet(onDismiss: () -> Unit, onSignedIn: (OnlineUser) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by rememberSaveable { mutableStateOf(false) }
    var invite by rememberSaveable { mutableStateOf("") }
    var nickname by rememberSaveable { mutableStateOf(readPlayerName(context)) }
    var identity by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    var serverError by remember { mutableStateOf<String?>(null) }

    val inviteErr = if (submitted && !importing) JoinValidation.invite(invite) else null
    val nickErr = if (submitted && !importing) AccountValidation.nickname(nickname) else null
    val idErr = if (submitted && importing) JoinValidation.identity(identity) else null

    fun submit() {
        if (busy) return
        submitted = true
        serverError = null
        val valid = if (importing) JoinValidation.identity(identity) == null
        else JoinValidation.invite(invite) == null && AccountValidation.nickname(nickname) == null
        if (!valid) return
        busy = true
        scope.launch {
            try {
                val user = if (importing) AccountApi.importIdentity(context, identity)
                else AccountApi.join(context, invite, nickname)
                onSignedIn(user)
                onDismiss()
            } catch (e: Exception) {
                serverError = e.userMessage()
            } finally {
                busy = false
            }
        }
    }

    StudioSheet(
        title = "加入服务器",
        onDismiss = { if (!busy) onDismiss() },
        confirm = if (importing) "导入身份" else "加入",
        onConfirm = ::submit,
        confirmEnabled = !busy,
        keepOpen = busy || invite.isNotEmpty() || identity.isNotEmpty(),
    ) {
        BusyBar(busy)
        ActionChoices(listOf("邀请码加入", "导入身份码"), if (importing) 1 else 0) {
            if (!busy) { importing = it == 1; submitted = false; serverError = null }
        }
        if (importing) {
            SheetNote("在原来的手机「设置 › 身份码」里复制，粘贴到这里，就能沿用原来的昵称、头像和账本记录。")
            AccountField(
                identity, { identity = it }, "身份码", error = idErr, enabled = !busy,
                keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done, onDone = ::submit,
            )
        } else {
            SheetNote("向服务器主人要邀请码。同一台服务器上昵称不能重名。")
            AccountField(
                invite, { invite = it }, "邀请码", error = inviteErr, enabled = !busy,
                keyboardType = KeyboardType.Ascii,
            )
            AccountField(
                nickname, { nickname = it }, "昵称", error = nickErr, hint = "默认取本机资料里的昵称，之后可以修改",
                enabled = !busy, imeAction = ImeAction.Done, onDone = ::submit,
            )
        }
        serverError?.let { SheetNote(it, error = true) }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun EditNicknameSheet(user: OnlineUser, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var nickname by rememberSaveable { mutableStateOf(user.nickname) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val nickErr = AccountValidation.nickname(nickname)
    fun save() {
        if (busy || nickErr != null) return
        busy = true
        error = null
        scope.launch {
            try {
                AccountApi.updateNickname(context, nickname)
                onDismiss()
            } catch (e: Exception) {
                error = e.userMessage()
            } finally {
                busy = false
            }
        }
    }
    StudioSheet(
        title = "修改昵称",
        onDismiss = { if (!busy) onDismiss() },
        confirm = "保存",
        onConfirm = ::save,
        confirmEnabled = !busy && nickErr == null,
        keepOpen = busy || nickname != user.nickname,
    ) {
        BusyBar(busy)
        AccountField(nickname, { nickname = it }, "昵称", error = nickErr, hint = "同一台服务器上不能重名", enabled = !busy,
            imeAction = ImeAction.Done, onDone = ::save)
        error?.let { SheetNote(it, error = true) }
        Spacer(Modifier.height(4.dp))
    }
}

/** Shows the identity code with a copy button: the code is the identity, so it carries a keep-it-safe warning. */
@Composable
private fun IdentityCodeSheet(onDismiss: () -> Unit, onCopied: () -> Unit, onImport: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val code = remember { AccountApi.identityCode(context).orEmpty() }
    StudioSheet(
        title = "身份码",
        onDismiss = onDismiss,
        confirm = "复制身份码",
        onConfirm = { clipboard.setText(AnnotatedString(code)); onCopied(); onDismiss() },
        confirmEnabled = code.isNotEmpty(),
        cancel = "关闭",
    ) {
        SheetNote("换手机或重装后，在新手机「加入服务器」页选择「导入身份码」并粘贴，就能继续用这个身份。身份码就是身份本身：像密码一样保管，不要发给别人；谁拿到它，谁就能冒充你。")
        Text(code, color = KBoardColors.ink, fontSize = 14.sp, lineHeight = 21.sp)
        SheetLink("导入另一个身份码（会替换当前身份）", onImport)
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun DevServerSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var value by rememberSaveable { mutableStateOf(ServerConfig.devServer(context).orEmpty()) }
    val err = AccountValidation.devServer(value)
    fun apply(v: String?) {
        ServerConfig.setDevServer(context, v)
        // A token from one server means nothing on another.
        AccountStore.clear(context)
        onDismiss()
    }
    StudioSheet(
        title = "开发服务器",
        onDismiss = onDismiss,
        confirm = "保存",
        onConfirm = { apply(value.trim().ifEmpty { null }) },
        confirmEnabled = err == null,
    ) {
        SheetNote("仅调试版可用。填写后改用明文 HTTP 连接该地址，留空则使用「联机服务器」的设置。保存会退出当前联网账号。")
        AccountField(
            value, { value = it }, "主机:端口", error = err, hint = "例如 10.0.2.2:8080",
            keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done,
        )
        if (value.isNotEmpty()) SheetLink("清除开发服务器") { apply(null) }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
internal fun AccountRow(title: String, subtitle: String? = null, destructive: Boolean = false, onClick: () -> Unit) {
    val p = KBoardColors
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, color = if (destructive) p.error else p.ink, fontSize = 15.sp)
        if (subtitle != null) Text(subtitle, color = p.mutedInk, fontSize = 13.sp)
    }
}

/** The "联网账号" card of the settings page (the page puts the group title above it). */
@Composable
internal fun AccountSettingsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = KBoardColors
    val user by remember { AccountStore.userFlow(context) }.collectAsState()
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmLogout by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val signedIn = user != null

    // Silent refresh once per signed-in display; a 401 clears the session inside OnlineApi.
    LaunchedEffect(signedIn) {
        if (signedIn) runCatching { AccountApi.refresh(context) }
    }

    val configured = onlineConfigured()
    val server = remember(configured, sheet) { ServerConfig.server(context) }
    Column(Modifier.fillMaxWidth().studioCard().padding(horizontal = 14.dp)) {
        val u = user
        AccountRow(
            "联机服务器",
            server?.let { it.label + if (it.pin != null) " · 已锁定证书指纹" else "" }
                ?: "未设置 · 可选，不影响人机、同桌和附近联机",
        ) { sheet = "server" }
        HorizontalDivider(color = p.divider)
        if (!configured) {
            AccountRow("加入服务器", "先设置联机服务器") { sheet = "server" }
        } else if (u == null) {
            AccountRow("加入服务器", "用邀请码加入，可进入联网房间与好友对局") { sheet = "account" }
        } else {
            Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.Center) {
                Text(u.nickname, color = p.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            HorizontalDivider(color = p.divider)
            AccountRow("修改昵称") { sheet = "profile" }
            HorizontalDivider(color = p.divider)
            AccountRow("身份码", "复制后可在新手机导入，沿用这个身份") { sheet = "identity" }
            HorizontalDivider(color = p.divider)
            AccountRow("退出此身份", destructive = true) { confirmLogout = true }
        }
        if (BuildConfig.DEBUG) {
            HorizontalDivider(color = p.divider)
            AccountRow("开发服务器", ServerConfig.devServer(context) ?: "未设置") { sheet = "dev" }
        }
    }
    notice?.let { Text(it, color = p.jade, fontSize = 14.sp) }

    when (sheet) {
        "account" -> AccountSheet(onDismiss = { sheet = null })
        "profile" -> user?.let { EditNicknameSheet(it) { sheet = null } } ?: run { sheet = null }
        "identity" -> IdentityCodeSheet(
            onDismiss = { sheet = null }, onCopied = { notice = "身份码已复制，请妥善保管" }, onImport = { sheet = "account" },
        )
        "dev" -> DevServerSheet { sheet = null }
        "server" -> ServerSheet(onDismiss = { sheet = null })
    }
    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.mutedInk,
            title = { Text("退出此身份", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "退出后，这部手机不再保留这个身份，而且无法找回。如果还没有复制身份码，退出后只能用邀请码以新身份加入，原来的昵称和账本记录就对不上了。",
                    fontSize = 16.sp, lineHeight = 23.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmLogout = false
                        AccountApi.leave(context)
                        notice = null
                    },
                    Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = p.error),
                ) { Text("退出此身份", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmLogout = false }, Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = p.mutedInk),
                ) { Text("取消", fontSize = 16.sp) }
            },
        )
    }
}
