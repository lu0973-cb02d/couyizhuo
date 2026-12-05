package com.kc.board.shared.party

/**
 * One shared party ledger and who is who at the table. The server (internet ledgers, members are
 * accounts) and a host phone (nearby ledgers, members are per-install ids) both hold one of these;
 * every other phone only sends requests and shows the [state] it gets back.
 *
 * Rules (friends, but no accidents): bets, top-ups, transfers and renames act on your own player or on
 * a player nobody joined as (someone without a phone); collecting, voiding and recording rounds is open
 * to everyone; removing a player is for its owner or the creator; undo takes back only your own latest
 * step (the creator may take back anyone's).
 *
 * Wire format, UTF-8 text in binary frames:
 * - phone → host: `hello\n<member id>\n<nickname>` (nearby only; the server knows its accounts),
 *   `op\n<LedgerOp.encode()>`, `undo`
 * - host → phone: [state], or `err\n<message>`, or `closed\n<message>`.
 *
 * Portraits (1.3.2) travel separately so older apps, which ignore unknown kinds, keep working:
 * - host → phone: [face] `face\n<player id>\n<avatar>` for each bound player, on join and on change;
 * - phone → nearby host: `face\n<avatar>`, sent only after a `face` arrived (an older host would refuse it).
 *   Internet ledgers take the portrait from the account instead.
 */
class PartyTable(
    val title: String,
    val createdBy: Long,
    val ledger: PartyLedger,
    /** player id → member id */
    private val members: LinkedHashMap<Int, Long> = LinkedHashMap(),
    /** member behind each logged operation, in order */
    private val actors: ArrayList<Long> = ArrayList(),
) {
    var revision = 0
        private set

    init {
        if (actors.size != ledger.history.size) { actors.clear(); repeat(ledger.history.size) { actors += createdBy } }
        members.keys.retainAll(ledger.playerList.map { it.id }.toSet())
    }

    fun playerOf(member: Long): Int? = members.entries.firstOrNull { it.value == member }?.key

    /** Players bound to a member (player id → member id); players without a phone are absent. */
    val bindings: Map<Int, Long> get() = LinkedHashMap(members)

    /**
     * Seats [member] as a player under [nickname] if they have none yet. Returns null when they are
     * (now) a player, or a message when the table is full (they can still watch).
     */
    fun join(member: Long, nickname: String, time: Long): String? {
        if (playerOf(member) != null) return null
        val name = freeName(nickname, ledger.playerList.map { it.name }.toSet())
        val id = ledger.addPlayer(name, time) ?: return "这本账已满 ${PartyLedger.MAX_PLAYERS} 人，你可以旁观"
        members[id] = member
        actors += member
        revision++
        return null
    }

    /** Applies [op] for [member]; returns null on success or the reason it was refused. */
    fun act(member: Long, op: LedgerOp, time: Long): String? {
        fun mine(id: Int): Boolean { val owner = members[id]; return owner == null || owner == member }
        val creator = createdBy == member
        val refusal = when (op) {
            is LedgerOp.Bet -> if (mine(op.id)) null else "只能替自己或没带手机的人下注"
            is LedgerOp.TopUp -> if (mine(op.id)) null else "只能给自己或没带手机的人补码"
            is LedgerOp.Transfer -> if (mine(op.from)) null else "只能从自己或没带手机的人那里转出"
            is LedgerOp.Rename -> if (mine(op.id) || creator) null else "只能改自己或没带手机的人的名字"
            is LedgerOp.RemovePlayer -> if (mine(op.id) || creator) null else "只有本人或开账本的人可以移除这位玩家"
            else -> null
        }
        if (refusal != null) return refusal
        if (!ledger.apply(op, time)) return "这一步现在不能记，请刷新后再试"
        if (op is LedgerOp.RemovePlayer) members.remove(op.id)
        actors += member
        revision++
        return null
    }

    fun canUndo(member: Long): Boolean = ledger.canUndo && (actors.lastOrNull() == member || createdBy == member)

    fun undo(member: Long): String? {
        if (!ledger.canUndo || actors.isEmpty()) return "没有可撤销的记录"
        if (!canUndo(member)) return "只能撤销自己记的上一步"
        if (!ledger.undo()) return "没有可撤销的记录"
        actors.removeAt(actors.size - 1)
        members.keys.retainAll(ledger.playerList.map { it.id }.toSet())
        revision++
        return null
    }

    /** Handles one request from [member]; returns an error to send back to them, or null. */
    fun request(member: Long, text: String, time: Long): String? = when {
        text == "undo" -> undo(member)
        text.startsWith("op\n") -> when (val op = LedgerOp.decode(text.removePrefix("op\n"))) {
            null -> "操作无法识别，请更新凑一桌"
            else -> act(member, op, time)
        }
        else -> "无法识别的请求"
    }

    /** What [member] should see; [online] are the members connected right now. */
    fun state(member: Long, online: Set<Long>): String = listOf(
        "state", revision.toString(), (playerOf(member) ?: -1).toString(), if (createdBy == member) "1" else "0",
        members.keys.joinToString(","), members.filterValues { it in online }.keys.joinToString(","),
        if (canUndo(member)) "1" else "0", title, ledger.encode(),
    ).joinToString("\n")

    /** "playerId:memberId,..." and "memberId,..." for storage. */
    fun membersText(): String = members.entries.joinToString(",") { "${it.key}:${it.value}" }
    fun actorsText(): String = actors.joinToString(",")

    companion object {
        fun error(message: String) = "err\n$message"
        fun closed(message: String) = "closed\n$message"
        fun face(player: Int, avatar: String) = "face\n$player\n$avatar"

        /** Parses a host's `face` message into player id and avatar text (validate the avatar before use). */
        fun parseFace(text: String): Pair<Int, String>? {
            val l = text.split('\n', limit = 3)
            if (l.size != 3 || l[0] != "face") return null
            val player = l[1].toIntOrNull() ?: return null
            return player to l[2]
        }

        /** A fresh table whose creator is its first player. Null when the name or chips are unusable. */
        fun create(title: String, creator: Long, nickname: String, mode: LedgerMode, chips: Int): PartyTable? {
            val ledger = PartyLedger.create(mode, listOf(freeName(nickname, emptySet())), chips, minPlayers = 1) ?: return null
            return PartyTable(cleanTitle(title), creator, ledger, linkedMapOf(ledger.playerList.first().id to creator))
        }

        fun restore(title: String, creator: Long, ledger: String, members: String, actors: String): PartyTable? = try {
            val decoded = PartyLedger.decode(ledger) ?: throw IllegalArgumentException()
            val map = LinkedHashMap<Int, Long>()
            members.split(',').filter { it.isNotEmpty() }.forEach { pair ->
                val (p, m) = pair.split(':'); map[p.toInt()] = m.toLong()
            }
            PartyTable(title, creator, decoded, map, ArrayList(actors.split(',').filter { it.isNotEmpty() }.map(String::toLong)))
        } catch (e: Exception) {
            null
        }

        fun cleanTitle(title: String) = title.filterNot(Char::isISOControl).trim().take(24).ifEmpty { "聚会记分" }

        /** A player name from a nickname that fits the ledger's rules and is not taken yet. */
        fun freeName(nickname: String, taken: Set<String>): String {
            val base = nickname.filterNot(Char::isISOControl).trim().take(PartyLedger.MAX_NAME - 3).ifEmpty { "玩家" }
            if (base !in taken) return base
            var n = 2
            while ("$base$n" in taken) n++
            return "$base$n"
        }
    }
}

/** A phone's view of a shared ledger, parsed from [PartyTable.state]. */
data class PartyView(
    val revision: Int,
    val me: Int,
    val creator: Boolean,
    val bound: Set<Int>,
    val online: Set<Int>,
    val canUndo: Boolean,
    val title: String,
    val ledger: PartyLedger,
) {
    companion object {
        fun parse(text: String): PartyView? = try {
            val l = text.split('\n', limit = 9)
            require(l.size == 9 && l[0] == "state")
            fun ids(s: String) = s.split(',').filter { it.isNotEmpty() }.map(String::toInt).toSet()
            PartyView(l[1].toInt(), l[2].toInt(), l[3] == "1", ids(l[4]), ids(l[5]), l[6] == "1", l[7],
                PartyLedger.decode(l[8]) ?: throw IllegalArgumentException())
        } catch (e: Exception) {
            null
        }
    }
}
