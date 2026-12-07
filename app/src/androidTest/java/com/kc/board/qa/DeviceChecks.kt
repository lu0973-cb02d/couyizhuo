package com.kc.board.qa

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import com.google.zxing.RGBLuminanceSource
import com.kc.board.net.*
import com.kc.board.shared.table.*
import com.kc.board.ui.*
import java.io.File
import java.util.concurrent.FutureTask

/** Uses Android framework instrumentation only. All writes go to a unique test profile. */
class DeviceChecks : Instrumentation() {
    private lateinit var args: Bundle
    private val log = mutableListOf<String>()
    private var failures = 0

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); args = arguments ?: Bundle(); start() }

    override fun onStart() {
        val part = args.getString("part") ?: "all"
        if (part in listOf("all", "media")) {
            group("Android decodes all 19 studio sound samples", { verifyStudioSamples(targetContext) })
            group("Chinese launcher label and native icon at small and large sizes", ::launcherIcon)
            group("Invitation QR encodes, decodes, preserves leading zeros, rotates and rejects unrelated contents", ::qr)
            group("Android photo crop, JPEG limit, profile persistence, background save/remove", ::media)
        }
        if (part in listOf("all", "network")) {
            for (game in TableGame.entries.filter { !it.isDeal }) {
                group("Android NSD and TCP " + game.name + " discovery, turn, synchronization and resignation") { network(game) }
            }
            group("Android NSD and TCP BLACKJACK room with computer fill-in, private views, betting and shared score sheet", ::dealNetwork)
            for (game in listOf(TableGame.ZHAJINHUA, TableGame.DOUDIZHU, TableGame.HOLDEM))
                group("Android NSD and TCP ${game.name} room with computer fill-in, private views and shared score sheet") { cardNetwork(game) }
        }
        if (part in listOf("all", "party")) group("Android NSD and TCP shared party ledger: host, discovery, hello, ownership, undo, reconnect and end", ::partyNearby)
        // Needs the server in plain mode on the host machine (10.0.2.2:8080); not part of "all".
        if (part == "partyOnline") group("Internet shared party ledger through the KBoard server: accounts, create, join, ownership, undo and leave", ::partyOnline)
        if (part in listOf("all", "direct")) group("Android unicast with NSD unavailable, manual confirmation, wrong instance, scoped invite, move and resignation", ::direct)
        if (part == "bleHost" || part == "bleGuest") {
            group("Two-device Android BLE " + part + " discovery, GATT turns and resignation") { bluetoothPair(part == "bleHost") }
        }
        if (part in listOf("all", "ui")) group("Android UI games, settings and persistence") { runUiGameChecks(this) }
        if (part in listOf("all", "profile")) group("Android photo editor keeps the draft on Back and the saved photo on cancel") { runUiPhotoChecks(this) }
        if (log.isEmpty()) { failures++; log += "Unknown test selection" }
        finish(if (failures == 0) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", "\n" + log.joinToString("\n") + "\nfailures=" + failures + "\n") })
    }

    private fun group(name: String, run: () -> Unit) {
        try { run(); log += "PASS " + name } catch (e: Throwable) {
            failures++
            log += "FAIL " + name + ": " + (e.cause ?: e).stackTraceToString().take(3000)
        }
        sendStatus(0, Bundle().apply { putString("stream", log.last() + "\n") })
    }

    internal class PrivateProfile(context: Context, val tag: String, val noNsd: Boolean = false) : ContextWrapper(context) {
        private val folder = File(context.cacheDir, "device-check-" + tag).also { it.mkdirs() }
        override fun getFilesDir(): File = folder
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = if (noNsd && name == Context.NSD_SERVICE) null else super.getSystemService(name)
        override fun getSharedPreferences(name: String, mode: Int) = baseContext.getSharedPreferences("qa." + tag + "." + name, mode)
        fun cleanup() { folder.deleteRecursively() }
    }

    private fun launcherIcon() {
        val manager = targetContext.packageManager
        val info = targetContext.applicationInfo
        check(info.loadLabel(manager).toString() == "凑一桌")
        val drawable = manager.getApplicationIcon(info)
        for (size in listOf(36, 96)) {
            val frame = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(android.graphics.Canvas(frame))
            val colors = mutableSetOf<Int>()
            var nontransparent = 0
            for (y in 0 until size) for (x in 0 until size) {
                val rgb = frame.getPixel(x, y)
                if (Color.alpha(rgb) > 200) { nontransparent++; colors.add(rgb) }
            }
            check(nontransparent > size * size / 2 && colors.size >= 4)
        }
    }

    private fun qr() {
        for (raw in listOf("0000", "0074", "8203", "9999")) {
            val matrix = RoomQrCodec.grid(raw)
            val n = matrix.width * 7
            for (quarter in 0..3) {
                val pixels = IntArray(n * n)
                for (y in 0 until n) for (x in 0 until n) {
                    val mx = when (quarter) { 1 -> y; 2 -> n - 1 - x; 3 -> n - 1 - y; else -> x }
                    val my = when (quarter) { 1 -> n - 1 - x; 2 -> n - 1 - y; 3 -> x; else -> y }
                    pixels[y * n + x] = if (matrix[mx / 7, my / 7]) Color.rgb(16, 40, 36) else Color.WHITE
                }
                check(RoomQrCodec.read(RGBLuminanceSource(n, n, pixels)) == raw)
            }
        }
        check(RoomQrCodec.codeIn("https://example.org/0001") == null)
        check(RoomQrCodec.codeIn("12345") == null)
        check(RoomQrCodec.codeIn("０１２３") == null)
    }

    private fun media() {
        val profile = PrivateProfile(targetContext, "media-" + SystemClock.elapsedRealtimeNanos())
        try {
            val nickname = "棋".repeat(22) + "🎲"
            profilePrefs(profile).edit().putString("nickname", nickname).commit()
            check(readPlayerName(profile) == nickname)
            val historical = "云".repeat(23) + "🎲"
            profilePrefs(profile).edit().putString("nickname", historical).commit()
            check(readPlayerName(profile) == "云".repeat(23))
            check(profilePrefs(profile).getString("nickname", null) == historical)
            val source = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888)
            for (y in 0 until 100) for (x in 0 until 160)
                source.setPixel(x, y, if (x < 80) Color.RED else Color.BLUE)
            val rect = cropBox(160, 100, 1f, 2f, 0f, .5f)
            check(rect.left == 0 && rect.top == 25 && rect.width() == 50)
            saveCroppedImage(profile, ImageSlot.AVATAR, source, rect)
            val avatar = readPlayerAvatar(profile)
            check(Avatars.valid(avatar))
            val bytes = Base64.decode(avatar.substring(1), Base64.NO_WRAP)
            check(bytes.size <= 4096)
            val visible = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            check(visible.width == 64 && visible.height == 64 && Color.red(visible.getPixel(32, 32)) > 225)
            val page = cropBox(160, 100, ImageSlot.PAGE.aspect, 1f, 1f, .5f)
            saveCroppedImage(profile, ImageSlot.PAGE, source, page)
            val file = imageAsset(profile, ImageSlot.PAGE, profilePrefs(profile).getString(ImageSlot.PAGE.key, null)!!, false)
            val after = BitmapFactory.decodeFile(file.path)
            check(after.width == 60 && after.height == 100 && Color.blue(after.getPixel(30, 50)) > 225)
            check(profilePrefs(profile).contains(ImageSlot.PAGE.key))
            val master = checkNotNull(editorSource(profile, ImageSlot.PAGE))
            val sourceBytes = master.readBytes()
            val recipe = PhotoRecipe(1f, 1f, .5f, 0, .6f, PhotoLook(.7f, .9f, 0f, 3f, .42f))
            saveCroppedImage(profile, ImageSlot.PAGE, source, page, source, recipe, master)
            val edited = imageAsset(profile, ImageSlot.PAGE, profilePrefs(profile).getString(ImageSlot.PAGE.key, null)!!, false)
            val pixel = BitmapFactory.decodeFile(edited.path).getPixel(30, 50)
            check(kotlin.math.abs(Color.red(pixel) - Color.blue(pixel)) < 6)
            check(PhotoRecipe.read(profile, ImageSlot.PAGE, .6f) == recipe)
            check(checkNotNull(editorSource(profile, ImageSlot.PAGE)).readBytes().contentEquals(sourceBytes))
            check(!file.exists())
            removeBackground(profile, ImageSlot.PAGE)
            check(!edited.exists() && editorSource(profile, ImageSlot.PAGE) == null)
            check(!file.exists() && !profilePrefs(profile).contains(ImageSlot.PAGE.key))
        } finally {
            profilePrefs(profile).edit().clear().commit()
            profile.cleanup()
        }
    }

    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }
        runOnMainSync(task)
        return task.get()
    }
    private fun until(label: String, wait: Long = 14000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + wait
        while (SystemClock.elapsedRealtime() < end) {
            if (main(condition)) return
            SystemClock.sleep(75)
        }
        error("Timed out awaiting " + label)
    }

    /** Runs on two independent Android radios, with the host announcing a unique instance to the test driver. */
    private fun bluetoothPair(isHost: Boolean) {
        val profile = PrivateProfile(targetContext, "ble-" + SystemClock.elapsedRealtimeNanos())
        val room = main { RoomController(profile) }
        fun progress(line: String) = sendStatus(0, Bundle().apply { putString("stream", line + "\n") })
        try {
            if (isHost) {
                main { room.host(NearbyTransport.BLE, TableGame.GOMOKU, name = "蓝牙甲", avatar = "p1") }
                until("BLE host initialization") { room.state.phase == RoomPhase.LOBBY }
                progress(main { "BLE_ROOM " + room.state.roomCode + " " + room.state.instance })
            } else {
                val code = requireNotNull(args.getString("code"))
                val instance = requireNotNull(args.getString("instance"))
                main { room.discover(NearbyTransport.BLE) }
                until("advertised room " + code + " " + instance, 100000) {
                    room.state.nearby.any { it.id == code && it.instance == instance && !it.ambiguous }
                }
                progress("BLE_DISCOVERED " + code + " " + instance)
                main { room.join(room.state.nearby.single { it.id == code && it.instance == instance }, name = "蓝牙乙", avatar = "p6") }
            }
            until("GATT seat handshake", 120000) {
                room.state.members.count { it.connected } == 2 && room.state.mySeat == (if (isHost) 0 else 1)
            }
            check(main { room.state.members.associate { it.name to it.avatar } } == mapOf("蓝牙甲" to "p1", "蓝牙乙" to "p6"))
            main { room.setReady(true) }
            until("both ready and opening snapshot", 75000) { room.state.table != null }
            if (isHost) main { room.submit(TableAction.Place(7, 7)) }
            else {
                until("first stone arrived", 45000) { room.state.table?.revision == 1 }
                main { room.submit(TableAction.Place(7, 8)) }
            }
            until("both stone colors at the agreed intersections", 45000) {
                val board = room.state.table?.gomoku
                board?.stoneAt(7, 7)?.name == "BLACK" && board.stoneAt(7, 8)?.name == "WHITE"
            }
            if (isHost) main { room.submit(TableAction.Resign) }
            until("resignation acknowledged", 45000) {
                room.state.table?.finished == true && room.state.table?.winnerSeat == 1
            }
            val encoded = main { room.state.table!!.encode() }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray())
            progress("BLE_STATE " + digest.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') })
            if (isHost) {
                until("guest received the result and left", 50000) { room.state.members.none { it.seat == 1 && it.connected } }
            } else main { room.leave() }
        } catch (e: Throwable) {
            val state = main { room.state }
            throw AssertionError("BLE " + state.phase + ", " + state.message + ", nearby=" + state.nearby.size + ", seats=" + state.members.size, e)
        } finally {
            main { room.close() }
            profile.cleanup()
        }
    }

    private fun direct() {
        val tag = "unicast-" + SystemClock.elapsedRealtimeNanos()
        val profiles = listOf(PrivateProfile(targetContext, tag + "host", true), PrivateProfile(targetContext, tag + "guest", true))
        val (host, guest) = main { profiles.map { RoomController(it) } }
        try {
            main { host.host(NearbyTransport.LAN, TableGame.GOMOKU) }
            until("actual listener on Android") { host.lanEndpoints.isNotEmpty() && host.state.phase == RoomPhase.LOBBY }
            val (code, instance, endpoint) = main { Triple(host.state.roomCode, host.state.instance, host.lanEndpoints.first()) }
            // Connecting to the published address also validates that the displayed interface forwards to the actual listener.
            val wrong = (if (instance.startsWith('0')) "1" else "0") + instance.drop(1)
            main { guest.joinDirect(endpoint, code, wrong) }
            until("mismatched table rejected") { guest.state.phase == RoomPhase.IDLE && guest.state.message.contains("身份") }
            check(main { host.state.members.size == 1 })
            val wrongCode = (if (code.startsWith('0')) "1" else "0") + code.drop(1)
            main { guest.joinDirect(endpoint, wrongCode) }
            until("mismatched room code rejected") { guest.state.phase == RoomPhase.IDLE && guest.state.message.contains("不符") }
            main { guest.joinDirect(endpoint) }
            until("bare address shows identity review") { guest.directOffer?.id == code && guest.directOffer?.instance == instance }
            check(main { guest.state.phase == RoomPhase.JOINING && host.state.members.size == 1 })
            main { guest.cancelJoin() }
            check(main { guest.state.phase == RoomPhase.IDLE && host.state.members.size == 1 })
            main { guest.joinDirect(endpoint) }
            until("second identity review") { guest.directOffer?.id == code }
            main { guest.confirmDirectRoom() }
            until("manual join only after consent") { guest.state.mySeat == 1 && host.state.members.size == 2 }
            main { guest.leave() }
            until("manual guest left the room") { host.state.members.size == 1 }
            val invite = checkNotNull(RoomQrCodec.invitation(RoomInvite(code, NearbyTransport.LAN, instance, endpoint).link))
            val longName = "客".repeat(22) + "🎲"
            main { guest.joinDirect(checkNotNull(invite.endpoint), invite.code, invite.instance, name = longName) }
            until("scoped unicast join") { guest.state.mySeat == 1 && host.state.members.size == 2 }
            check(main { listOf(host, guest).all { it.state.members.single { member -> member.seat == 1 }.name == longName } })
            val newName = "松".repeat(24)
            main { guest.updateProfile(newName, "p4") }
            until("both rosters display the complete updated nickname") {
                listOf(host, guest).all { it.state.members.single { member -> member.seat == 1 }.name == newName }
            }
            main { host.setReady(true); guest.setReady(true) }
            until("unicast initial board") { host.state.table != null && guest.state.table != null }
            main { host.submit(TableAction.Place(7, 7)) }
            until("unicast black stone received") { guest.state.revision == 1 }
            main { guest.submit(TableAction.Place(7, 8)) }
            until("unicast white stone received") { host.state.revision == 2 && guest.state.revision == 2 }
            main { guest.submit(TableAction.Resign) }
            until("unicast final positions agree") {
                host.state.table?.encode() == "KB2|GOMOKU|2|0:p7,7|1:p7,8|1:r" && guest.state.table?.encode() == host.state.table?.encode()
            }
        } finally {
            main { guest.close(); host.close() }
            profiles.forEach { it.cleanup() }
        }
    }

    private fun dealNetwork() {
        val tag = "BJ" + SystemClock.elapsedRealtimeNanos()
        val profiles = listOf(PrivateProfile(targetContext, tag + "host"), PrivateProfile(targetContext, tag + "peer"))
        val (host, peer) = main { profiles.map { RoomController(it) } }
        fun view(c: RoomController) = c.state.deal?.let(com.kc.board.shared.deal.blackjack.BlackjackViewCodec::decode)
        try {
            val rules = com.kc.board.shared.deal.blackjack.BlackjackRules(insurance = false, lateSurrender = false)
            main { host.host(NearbyTransport.LAN, TableGame.BLACKJACK, 3, name = "庄友甲", avatar = "p1", rules = rules.encode(), fillComputers = true) }
            until("host registration") { host.state.phase == RoomPhase.LOBBY && host.state.roomCode.isNotEmpty() }
            val code = main { host.state.roomCode }
            main { peer.discover(NearbyTransport.LAN) }
            until("NSD visibility for blackjack") { peer.state.nearby.any { it.id == code } }
            main { peer.join(peer.state.nearby.first { it.id == code }, name = "庄友乙", avatar = "p6") }
            until("seat handshake") { host.state.members.size == 2 && peer.state.mySeat == 1 }
            check(main { peer.state.rules } == rules.encode()) { "rules not shared" }
            main { host.setReady(true); peer.setReady(true) }
            until("ready with an empty seat") { host.state.canStart }
            main { host.startGame() }
            until("private views on both") { view(host)?.viewer == 0 && view(peer)?.viewer == 1 }
            check(main { host.state.computers } == setOf(2)) { "empty seat not filled" }
            var hands = 0
            val deadline = SystemClock.elapsedRealtime() + 60_000
            while (hands < 2 && SystemClock.elapsedRealtime() < deadline) {
                for (c in listOf(host, peer)) main {
                    val v = view(c) ?: return@main
                    if (v.phase == com.kc.board.shared.deal.blackjack.BlackjackPhase.PLAYING && v.activeSeat != v.viewer)
                        check(v.dealer.getOrNull(1) == null) { "hole card leaked to seat ${v.viewer}" }
                    val move = when {
                        v.actions.any { it is com.kc.board.shared.deal.blackjack.BlackjackMove.Bet } -> com.kc.board.shared.deal.blackjack.BlackjackMove.Bet(10)
                        com.kc.board.shared.deal.blackjack.BlackjackMove.Stand in v.actions -> com.kc.board.shared.deal.blackjack.BlackjackMove.Stand
                        // A settled hand waits for every player to ask for the next one.
                        com.kc.board.shared.deal.blackjack.BlackjackMove.Next in v.actions -> com.kc.board.shared.deal.blackjack.BlackjackMove.Next
                        else -> null
                    }
                    if (move != null) c.act(move.encode())
                }
                Thread.sleep(300)
                hands = main { host.state.scores?.rounds ?: 0 }
            }
            check(hands >= 2) { "hands did not settle: ${main { host.state.message + "/" + peer.state.message }}" }
            until("score sheet synchronized") { peer.state.scores?.totals == host.state.scores?.totals && peer.state.scores?.rounds == hands }
            main { host.adjustScore(1, 200, "补充筹码") }
            until("top-up reaches peer") { peer.state.scores?.entries?.lastOrNull()?.note == "补充筹码" }
        } catch (err: Throwable) {
            val detail = main { listOf(host, peer).joinToString(" | ") { it.state.phase.name + "/" + it.state.message + "/nearby=" + it.state.nearby.size } }
            throw AssertionError(detail, err)
        } finally {
            main { peer.close(); host.close() }
            profiles.forEach { it.cleanup() }
        }
    }

    /** One host and one guest on real NSD/TCP; both play from their own views until a hand settles into the shared sheet. */
    private fun cardNetwork(game: TableGame) {
        val tag = game.name + SystemClock.elapsedRealtimeNanos()
        val profiles = listOf(PrivateProfile(targetContext, tag + "host"), PrivateProfile(targetContext, tag + "peer"))
        val (host, peer) = main { profiles.map { RoomController(it) } }
        val seats = game.seatRange.first.coerceAtLeast(3).coerceAtMost(game.seatRange.last)
        val random = kotlin.random.Random(game.ordinal)
        fun decide(text: String): String? = when (game) {
            TableGame.ZHAJINHUA -> com.kc.board.shared.deal.zhajinhua.ZhajinhuaViewCodec.decode(text)?.let { com.kc.board.shared.deal.zhajinhua.ZhajinhuaComputer.decide(it, 1, random)?.encode() }
            TableGame.DOUDIZHU -> com.kc.board.shared.deal.doudizhu.DoudizhuViewCodec.decode(text)?.let { com.kc.board.shared.deal.doudizhu.DoudizhuComputer.decide(it, 1, random)?.encode() }
            TableGame.HOLDEM -> com.kc.board.shared.deal.holdem.HoldemViewCodec.decode(text)?.let { com.kc.board.shared.deal.holdem.HoldemComputer.decide(it, 1, random)?.encode() }
            else -> null
        }
        try {
            val rules = com.kc.board.shared.deal.DealGames.defaultRules(game)
            main { host.host(NearbyTransport.LAN, game, seats, name = "牌友甲", avatar = "p1", rules = rules, fillComputers = true) }
            until("host registration") { host.state.phase == RoomPhase.LOBBY && host.state.roomCode.isNotEmpty() }
            val code = main { host.state.roomCode }
            main { peer.discover(NearbyTransport.LAN) }
            until("NSD visibility for " + game.name) { peer.state.nearby.any { it.id == code } }
            main { peer.join(peer.state.nearby.first { it.id == code }, name = "牌友乙", avatar = "p6") }
            until("seat handshake") { host.state.members.size == 2 && peer.state.mySeat == 1 }
            main { host.setReady(true); peer.setReady(true) }
            until("ready with empty seats") { host.state.canStart }
            main { host.startGame() }
            until("private views on both") { host.state.deal != null && peer.state.deal != null }
            check(main { host.state.computers }.size == seats - 2) { "empty seats not filled" }
            val deadline = SystemClock.elapsedRealtime() + 150_000
            while (main { host.state.scores?.rounds ?: 0 } < 1 && SystemClock.elapsedRealtime() < deadline) {
                for (c in listOf(host, peer)) main { c.state.deal?.let(::decide)?.let(c::act) }
                Thread.sleep(250)
            }
            val rounds = main { host.state.scores?.rounds ?: 0 }
            check(rounds >= 1) { "no hand settled: ${main { host.state.message + "/" + peer.state.message }}" }
            until("score sheet synchronized") { peer.state.scores?.totals == host.state.scores?.totals }
        } catch (err: Throwable) {
            val detail = main { listOf(host, peer).joinToString(" | ") { it.state.phase.name + "/" + it.state.message + "/nearby=" + it.state.nearby.size } }
            throw AssertionError(detail, err)
        } finally {
            main { peer.close(); host.close() }
            profiles.forEach { it.cleanup() }
        }
    }

    private fun partyNearby() {
        val tag = "party" + SystemClock.elapsedRealtimeNanos()
        val profiles = listOf(PrivateProfile(targetContext, tag + "host"), PrivateProfile(targetContext, tag + "guest"), PrivateProfile(targetContext, tag + "rooms"))
        profiles[0].getSharedPreferences("kboard.settings", 0).edit().putString("nickname", "庄家甲").commit()
        profiles[1].getSharedPreferences("kboard.settings", 0).edit().putString("nickname", "玩家乙").commit()
        val (host, guest) = main { profiles.take(2).map { PartyController(it) } }
        val rooms = main { RoomController(profiles[2]) }
        try {
            main { host.hostNearby(PartyLink.LAN, "周五局", com.kc.board.shared.party.LedgerMode.CHIPS, 500) }
            until("host ledger open") { host.state.hosting && host.state.view != null && host.state.code.isNotEmpty() }
            val code = main { host.state.code }
            check(main { host.state.view!!.ledger.playerList.single().name == "庄家甲" && host.state.view!!.creator })
            main { guest.discover(PartyLink.LAN); rooms.discover(NearbyTransport.LAN) }
            until("party ledger visible over NSD") { guest.state.nearby.any { it.code == code } }
            SystemClock.sleep(800)
            check(main { rooms.state.nearby.none { it.id == code } }) { "game room search must not list party ledgers" }
            main { guest.joinNearby(guest.state.nearby.first { it.code == code }) }
            until("guest seated by hello") { guest.state.phase == PartyPhase.CONNECTED && (guest.state.view?.me ?: -1) >= 0 }
            until("host sees guest") { host.state.view!!.ledger.playerList.size == 2 && host.state.view!!.online.size == 2 }
            val hostId = main { host.state.view!!.me }
            val guestId = main { guest.state.view!!.me }
            check(main { guest.state.view!!.ledger.player(guestId)!!.name == "玩家乙" && !guest.state.view!!.creator })
            // Local validation: a bet above the balance is not sent at all.
            check(main { !guest.send(com.kc.board.shared.party.LedgerOp.Bet(guestId, 600)) })
            check(main { guest.send(com.kc.board.shared.party.LedgerOp.Bet(guestId, 100)) })
            until("guest bet reaches host") { host.state.view!!.ledger.pot == 100 }
            // The host cannot spend the guest's chips.
            check(main { !host.send(com.kc.board.shared.party.LedgerOp.Bet(guestId, 50)) && host.state.message.contains("自己") })
            // The guest cannot spend the host's chips either: the host refuses and says why.
            check(main { guest.send(com.kc.board.shared.party.LedgerOp.Bet(hostId, 50)) })
            until("refusal reaches guest") { guest.state.message.contains("自己") }
            check(main { host.send(com.kc.board.shared.party.LedgerOp.Bet(hostId, 200)) })
            until("guest sees both bets") { guest.state.view!!.ledger.pot == 300 }
            check(main { guest.send(com.kc.board.shared.party.LedgerOp.Collect(listOf(guestId))) })
            until("guest won the pot") { host.state.view!!.ledger.player(guestId)!!.balance == 700 && guest.state.view!!.ledger.pot == 0 }
            check(main { guest.state.view!!.canUndo && host.state.view!!.canUndo })
            main { guest.undo() }
            until("undo restores pot") { host.state.view!!.ledger.pot == 300 && guest.state.view!!.ledger.pot == 300 }
            // A dropped guest finds the same ledger again and keeps its player.
            main { guest.leave() }
            until("host marks guest offline") { host.state.view!!.online.size == 1 }
            main { guest.discover(PartyLink.LAN) }
            until("ledger visible again") { guest.state.nearby.any { it.code == code } }
            main { guest.joinNearby(guest.state.nearby.first { it.code == code }) }
            until("same player after rejoin") { guest.state.phase == PartyPhase.CONNECTED && guest.state.view?.me == guestId }
            check(main { host.state.view!!.ledger.playerList.size == 2 })
            // Ending on the host closes it for the guest, who keeps a copy of the final ledger.
            val before = main { PartyBooks.list(profiles[1].getSharedPreferences("kboard.settings", 0)).size }
            main { host.leave() }
            until("guest told the ledger ended") { guest.state.phase == PartyPhase.IDLE && guest.state.message.contains("结束") }
            check(main { PartyBooks.list(profiles[1].getSharedPreferences("kboard.settings", 0)).size == before + 1 })
            check(main { PartyBooks.list(profiles[0].getSharedPreferences("kboard.settings", 0)).any { it.meta.title == "周五局" && it.ledger.pot == 300 } })
        } catch (e: Throwable) {
            val h = main { host.state }; val g = main { guest.state }
            throw IllegalStateException("${e.message} | host ${h.phase} '${h.message}' pot=${h.view?.ledger?.pot} rev=${h.view?.revision} / guest ${g.phase} '${g.message}' pot=${g.view?.ledger?.pot} rev=${g.view?.revision} nearby=${g.nearby.size}")
        } finally {
            main { host.leave(); guest.leave(); rooms.close() }
            profiles.forEach { it.cleanup() }
        }
    }

    private fun partyOnline() {
        val tag = "netparty" + SystemClock.elapsedRealtimeNanos()
        val profiles = listOf(PrivateProfile(targetContext, tag + "a"), PrivateProfile(targetContext, tag + "b"))
        val invite = args.getString("invite") ?: "qa-invite-code"
        profiles.forEachIndexed { i, p ->
            com.kc.board.online.ServerConfig.setDevServer(p, "10.0.2.2:8080")
            kotlinx.coroutines.runBlocking {
                // The dev server (fresh database) runs with join.invite_code=<-e invite value>; nicknames must be unique there.
                com.kc.board.online.AccountApi.join(p, invite, if (i == 0) "东家" else "西家")
            }
        }
        val (a, b) = main { profiles.map { PartyController(it) } }
        try {
            main { a.createOnline("线上局", com.kc.board.shared.party.LedgerMode.CHIPS, 300) }
            until("ledger created on the server") { a.state.phase == PartyPhase.CONNECTED && a.state.view != null }
            val code = main { a.state.code }
            check(main { a.state.view!!.creator && a.state.view!!.ledger.player(a.state.view!!.me)!!.name == "东家" })
            main { b.joinOnline("0000".takeIf { it != code } ?: "0001") }
            until("unknown code refused") { b.state.phase == PartyPhase.IDLE && b.state.message.isNotEmpty() }
            main { b.joinOnline(code) }
            until("second account seated") { b.state.phase == PartyPhase.CONNECTED && (b.state.view?.me ?: -1) >= 0 }
            until("creator sees both online") { a.state.view!!.online.size == 2 }
            val ai = main { a.state.view!!.me }; val bi = main { b.state.view!!.me }
            check(main { b.state.view!!.ledger.player(bi)!!.name == "西家" })
            check(main { b.send(com.kc.board.shared.party.LedgerOp.Bet(bi, 120)) })
            until("bet through the server") { a.state.view!!.ledger.pot == 120 }
            check(main { b.send(com.kc.board.shared.party.LedgerOp.Bet(ai, 10)) })
            until("server refuses spending someone else's chips") { b.state.message.contains("自己") }
            check(main { a.send(com.kc.board.shared.party.LedgerOp.Bet(ai, 30)) })
            check(main { a.send(com.kc.board.shared.party.LedgerOp.Collect(listOf(ai))) })
            until("creator collected") { b.state.view!!.ledger.pot == 0 && b.state.view!!.ledger.player(ai)!!.balance == 420 }
            main { b.undo() }
            until("not your step to undo") { b.state.message.contains("自己") || b.state.message.contains("撤销") }
            main { a.undo() }
            until("creator undid the collect") { b.state.view!!.ledger.pot == 150 }
            main { b.leave() }
            until("creator sees one online") { a.state.view!!.online.size == 1 }
            check(main { b.state.phase == PartyPhase.IDLE })
        } catch (e: Throwable) {
            val x = main { a.state }; val y = main { b.state }
            throw IllegalStateException("${e.message} | a ${x.phase} '${x.message}' pot=${x.view?.ledger?.pot} / b ${y.phase} '${y.message}' pot=${y.view?.ledger?.pot}")
        } finally {
            main { a.leave(); b.leave() }
            profiles.forEach { it.cleanup() }
        }
    }

    private fun network(game: TableGame) {
        val tag = game.name + SystemClock.elapsedRealtimeNanos()
        val profiles = listOf(PrivateProfile(targetContext, tag + "host"), PrivateProfile(targetContext, tag + "peer"))
        val (host, peer) = main { profiles.map { RoomController(it) } }
        try {
            main { host.host(NearbyTransport.LAN, game, 2, name = "棋手甲", spectator = false, avatar = "p1") }
            until("host registration") { host.state.phase == RoomPhase.LOBBY && host.state.roomCode.isNotEmpty() }
            val code = main { host.state.roomCode }
            main { peer.discover(NearbyTransport.LAN) }
            until("NSD visibility for " + game.name) { peer.state.nearby.any { it.id == code } }
            main { peer.join(peer.state.nearby.first { it.id == code }, name = "棋手乙", spectator = false, avatar = "p6") }
            until("seat handshake") { host.state.members.size == 2 && peer.state.mySeat == 1 }
            main { host.setReady(true); peer.setReady(true) }
            until("both ready") { host.state.canStart || host.state.table != null }
            main { if (host.state.table == null) host.startGame() }
            until("initial table snapshot") { host.state.table != null && peer.state.table != null }
            when (game) {
                TableGame.GOMOKU -> {
                    main { host.submit(TableAction.Place(7, 7)) }
                    until("black stone on peer") { peer.state.table?.revision == 1 }
                    main { peer.submit(TableAction.Place(7, 8)) }
                    until("white stone on host") { host.state.table?.revision == 2 }
                }
                TableGame.XIANGQI -> {
                    main { host.submit(TableAction.Move(0, 6, 0, 5)) }
                    until("red soldier on peer") { peer.state.table?.revision == 1 }
                    main { peer.submit(TableAction.Move(0, 3, 0, 4)) }
                    until("black soldier on host") { host.state.table?.revision == 2 }
                }
                TableGame.LUDO -> {
                    main { host.roll() }
                    until("host dice on both") { peer.state.table?.revision == 1 }
                }
                else -> error("board games only")
            }
            until("identical serialized state") {
                host.state.table!!.encode() == peer.state.table!!.encode()
            }
            main { peer.submit(TableAction.Resign) }
            until("remote resignation") {
                host.state.table?.finished == true && host.state.table?.winnerSeat == 0 &&
                    host.state.table?.encode() == peer.state.table?.encode()
            }
        } catch (err: Throwable) {
            val detail = main { listOf(host, peer).joinToString(" | ") { it.state.phase.name + "/" + it.state.message + "/nearby=" + it.state.nearby.size } }
            throw AssertionError(detail, err)
        } finally {
            main { peer.close(); host.close() }
            profiles.forEach { it.cleanup() }
        }
    }
}
