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
import androidx.compose.ui.platform.LocalContext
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
import com.kc.board.online.OnlineApi
import com.kc.board.online.check
import com.kc.board.online.OnlineException
import com.kc.board.online.ServerAddress
import com.kc.board.online.OnlineUser
import com.kc.board.online.ServerConfig
import kotlinx.coroutines.launch

private enum class AccountMode { LOGIN, REGISTER, FORGOT, RESET }

private fun Throwable.userMessage(): String = (this as? OnlineException)?.message ?: "操作失败，请稍后再试"

/** One text field with inline error, masked + show/hide toggle when [secret]. */
@Composable
private fun AccountField(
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
        SheetNote("互联网联机是可选功能，需要你或朋友自己部署的凑一桌服务器（见源码 server/deploy）。不设置也不影响人机、同桌、蓝牙和局域网联机。")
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

/** Sign in / register / password recovery. [onSignedIn] runs after the session is stored. */
@Composable
private fun SignInSheet(onDismiss: () -> Unit, onSignedIn: (OnlineUser) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by rememberSaveable { mutableStateOf(AccountMode.LOGIN) }
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var nickname by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var invite by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    var serverError by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }

    fun switchTo(next: AccountMode) {
        mode = next
        submitted = false
        serverError = null
        info = null
        if (next != AccountMode.RESET) { code = ""; if (next != AccountMode.REGISTER) confirm = "" }
    }

    val userErr = if (submitted) AccountValidation.username(username) else null
    val passErr = if (submitted && mode != AccountMode.LOGIN) AccountValidation.password(password)
        else if (submitted && password.isEmpty()) "请输入密码" else null
    val confirmErr = if (submitted && mode == AccountMode.REGISTER) AccountValidation.confirm(password, confirm) else null
    val nickErr = if (submitted && nickname.isNotBlank()) AccountValidation.nickname(nickname) else null
    val mailErr = if (submitted) AccountValidation.email(email) else null
    val codeErr = if (submitted && mode == AccountMode.RESET) AccountValidation.code(code) else null

    fun submit() {
        if (busy) return
        submitted = true
        serverError = null
        info = null
        val valid = when (mode) {
            AccountMode.LOGIN -> AccountValidation.username(username) == null && password.isNotEmpty()
            AccountMode.REGISTER -> listOf(
                AccountValidation.username(username), AccountValidation.password(password),
                AccountValidation.confirm(password, confirm), AccountValidation.email(email),
                if (nickname.isNotBlank()) AccountValidation.nickname(nickname) else null,
            ).all { it == null }
            AccountMode.FORGOT -> AccountValidation.username(username) == null
            AccountMode.RESET -> AccountValidation.username(username) == null &&
                AccountValidation.password(password) == null && AccountValidation.code(code) == null
        }
        if (!valid) return
        busy = true
        scope.launch {
            try {
                when (mode) {
                    AccountMode.LOGIN -> AccountApi.login(context, username, password).also(onSignedIn)
                    AccountMode.REGISTER ->
                        AccountApi.register(context, username, password, nickname, email, invite).also(onSignedIn)
                    AccountMode.FORGOT -> {
                        val msg = AccountApi.forgot(context, username)
                        mode = AccountMode.RESET
                        submitted = false
                        password = ""
                        info = msg ?: "验证码已发送，请查收邮件"
                    }
                    AccountMode.RESET -> {
                        val msg = AccountApi.reset(context, username, code, password)
                        mode = AccountMode.LOGIN
                        submitted = false
                        password = ""; code = ""
                        info = msg ?: "密码已重置，请重新登录"
                    }
                }
                if (mode == AccountMode.LOGIN && info == null || mode == AccountMode.REGISTER) onDismiss()
            } catch (e: Exception) {
                serverError = e.userMessage()
            } finally {
                busy = false
            }
        }
    }

    val recovering = mode == AccountMode.FORGOT || mode == AccountMode.RESET
    StudioSheet(
        title = when (mode) {
            AccountMode.LOGIN -> "联网账号"
            AccountMode.REGISTER -> "联网账号"
            AccountMode.FORGOT, AccountMode.RESET -> "找回密码"
        },
        onDismiss = { if (!busy) onDismiss() },
        confirm = when (mode) {
            AccountMode.LOGIN -> "登录"
            AccountMode.REGISTER -> "注册并登录"
            AccountMode.FORGOT -> "发送验证码"
            AccountMode.RESET -> "重置密码"
        },
        onConfirm = ::submit,
        confirmEnabled = !busy,
        cancel = if (recovering) "返回登录" else "取消",
    ) {
        BusyBar(busy)
        if (!recovering) {
            ActionChoices(listOf("登录", "注册"), if (mode == AccountMode.LOGIN) 0 else 1) {
                if (!busy) switchTo(if (it == 0) AccountMode.LOGIN else AccountMode.REGISTER)
            }
        }
        info?.let { SheetNote(it) }
        if (mode == AccountMode.FORGOT) SheetNote("填写用户名，若该账号绑定了邮箱，会收到 6 位验证码。未绑定邮箱的账号无法在线找回。")
        AccountField(username, { username = it }, "用户名", error = userErr, enabled = !busy)
        when (mode) {
            AccountMode.LOGIN -> {
                AccountField(
                    password, { password = it }, "密码", error = passErr, secret = true, enabled = !busy,
                    imeAction = ImeAction.Done, onDone = ::submit,
                )
                SheetLink("忘记密码") { if (!busy) switchTo(AccountMode.FORGOT) }
            }
            AccountMode.REGISTER -> {
                AccountField(password, { password = it }, "密码", error = passErr, hint = "8-64 位", secret = true, enabled = !busy)
                AccountField(confirm, { confirm = it }, "确认密码", error = confirmErr, secret = true, enabled = !busy)
                AccountField(nickname, { nickname = it }, "昵称（可不填）", error = nickErr, hint = "不填则使用用户名", enabled = !busy)
                AccountField(
                    email, { email = it }, "邮箱（可不填）", error = mailErr, hint = "仅用于找回密码",
                    keyboardType = KeyboardType.Email, enabled = !busy,
                )
                AccountField(
                    invite, { invite = it }, "邀请码（可不填）", hint = "服务器要求时填写", enabled = !busy,
                    imeAction = ImeAction.Done, onDone = ::submit,
                )
            }
            AccountMode.FORGOT -> {}
            AccountMode.RESET -> {
                AccountField(
                    code, { code = it.filter(Char::isDigit).take(6) }, "邮件验证码", error = codeErr, enabled = !busy,
                    keyboardType = KeyboardType.NumberPassword,
                )
                AccountField(
                    password, { password = it }, "新密码", error = passErr, hint = "8-64 位", secret = true,
                    enabled = !busy, imeAction = ImeAction.Done, onDone = ::submit,
                )
                SheetLink("重新发送验证码") { if (!busy) switchTo(AccountMode.FORGOT) }
            }
        }
        serverError?.let { SheetNote(it, error = true) }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun EditProfileSheet(user: OnlineUser, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var nickname by rememberSaveable { mutableStateOf(user.nickname) }
    var email by rememberSaveable { mutableStateOf(user.email.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val nickErr = AccountValidation.nickname(nickname)
    val mailErr = AccountValidation.email(email)
    fun save() {
        if (busy || nickErr != null || mailErr != null) return
        busy = true
        error = null
        scope.launch {
            try {
                AccountApi.updateProfile(context, nickname, email)
                onDismiss()
            } catch (e: Exception) {
                error = e.userMessage()
            } finally {
                busy = false
            }
        }
    }
    StudioSheet(
        title = "修改昵称 / 邮箱",
        onDismiss = { if (!busy) onDismiss() },
        confirm = "保存",
        onConfirm = ::save,
        confirmEnabled = !busy && nickErr == null && mailErr == null,
    ) {
        BusyBar(busy)
        AccountField(nickname, { nickname = it }, "昵称", error = nickErr, enabled = !busy)
        AccountField(
            email, { email = it }, "邮箱（可不填）", error = mailErr, hint = "仅用于找回密码；清空即解除绑定",
            keyboardType = KeyboardType.Email, enabled = !busy, imeAction = ImeAction.Done, onDone = ::save,
        )
        error?.let { SheetNote(it, error = true) }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun ChangePasswordSheet(onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var old by rememberSaveable { mutableStateOf("") }
    var new by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val oldErr = if (submitted && old.isEmpty()) "请输入旧密码" else null
    val newErr = if (submitted) AccountValidation.password(new) else null
    val againErr = if (submitted) AccountValidation.confirm(new, again) else null
    fun save() {
        if (busy) return
        submitted = true
        error = null
        if (old.isEmpty() || AccountValidation.password(new) != null || AccountValidation.confirm(new, again) != null) return
        busy = true
        scope.launch {
            try {
                val msg = AccountApi.changePassword(context, old, new)
                onDone(msg ?: "密码已修改")
                onDismiss()
            } catch (e: Exception) {
                error = e.userMessage()
            } finally {
                busy = false
            }
        }
    }
    StudioSheet(
        title = "修改密码",
        onDismiss = { if (!busy) onDismiss() },
        confirm = "修改密码",
        onConfirm = ::save,
        confirmEnabled = !busy,
    ) {
        BusyBar(busy)
        AccountField(old, { old = it }, "旧密码", error = oldErr, secret = true, enabled = !busy)
        AccountField(new, { new = it }, "新密码", error = newErr, hint = "8-64 位", secret = true, enabled = !busy)
        AccountField(
            again, { again = it }, "确认新密码", error = againErr, secret = true, enabled = !busy,
            imeAction = ImeAction.Done, onDone = ::save,
        )
        error?.let { SheetNote(it, error = true) }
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
private fun AccountRow(title: String, subtitle: String? = null, destructive: Boolean = false, onClick: () -> Unit) {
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
            AccountRow("登录 / 注册", "先设置联机服务器") { sheet = "server" }
        } else if (u == null) {
            AccountRow("登录 / 注册", "登录后可进入联网房间与好友对局") { sheet = "account" }
        } else {
            Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.Center) {
                Text(u.nickname, color = p.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("账号 ${u.username}" + (u.email?.let { "　$it" } ?: ""), color = p.mutedInk, fontSize = 13.sp)
            }
            HorizontalDivider(color = p.divider)
            AccountRow("修改昵称 / 邮箱") { sheet = "profile" }
            HorizontalDivider(color = p.divider)
            AccountRow("修改密码") { sheet = "password" }
            HorizontalDivider(color = p.divider)
            AccountRow("退出登录", destructive = true) { confirmLogout = true }
        }
        if (BuildConfig.DEBUG) {
            HorizontalDivider(color = p.divider)
            AccountRow("开发服务器", ServerConfig.devServer(context) ?: "未设置") { sheet = "dev" }
        }
    }
    notice?.let { Text(it, color = p.jade, fontSize = 14.sp) }

    when (sheet) {
        "account" -> AccountSheet(onDismiss = { sheet = null })
        "profile" -> user?.let { EditProfileSheet(it) { sheet = null } } ?: run { sheet = null }
        "password" -> ChangePasswordSheet(onDismiss = { sheet = null }, onDone = { notice = it })
        "dev" -> DevServerSheet { sheet = null }
        "server" -> ServerSheet(onDismiss = { sheet = null })
    }
    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.mutedInk,
            title = { Text("退出登录", fontWeight = FontWeight.SemiBold) },
            text = { Text("退出后需要重新输入密码才能进入联网房间。", fontSize = 16.sp, lineHeight = 23.sp) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmLogout = false
                        scope.launch { AccountApi.logout(context) }
                        notice = null
                    },
                    Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = p.error),
                ) { Text("退出登录", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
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
