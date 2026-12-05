package com.kc.board.net;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.kc.board.shared.games.gomoku.GomokuAi;
import com.kc.board.shared.games.gomoku.GomokuStone;
import com.kc.board.shared.table.TableAction;
import com.kc.board.shared.table.TableGame;
import com.kc.board.shared.table.TableSession;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;

/** Hosts a production TCP room in a second Android process. Direct mode has no NSD service to announce the room. */
public final class LanPeerCheck extends Instrumentation implements NearbyEvents {
    private final CountDownLatch finished = new CountDownLatch(1);
    private final CountDownLatch seated = new CountDownLatch(1);
    private final Handler main = new Handler(Looper.getMainLooper());
    private RoomAuthority authority;
    private RoomState state;
    private LanTransport lan;
    private String code;
    private String instance;
    private String failure;
    private String finalTable;
    private boolean sawWhite;
    private boolean direct;
    private boolean identified;
    private boolean playerRoom;
    private RoomLink auditGuest;
    private int admissions;
    private boolean explicitLeave;
    private int playerThinkMs = 5000;
    private int pendingBlack = -1;
    private final GomokuAi black = new GomokuAi(GomokuStone.BLACK, 2, 1, kotlin.random.Random.Default);

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        var rng = new SecureRandom();
        code = arguments.getString("code", String.format(Locale.ROOT, "%04d", rng.nextInt(10000)));
        instance = arguments.getString("instance", String.format(Locale.ROOT, "%014x", rng.nextLong() & 0xffffffffffffffL));
        direct = Boolean.parseBoolean(arguments.getString("direct", "false"));
        playerRoom = Boolean.parseBoolean(arguments.getString("player", "false"));
        if (playerRoom) {
            try { playerThinkMs = Integer.parseInt(arguments.getString("thinkMs", "5000")); }
            catch (NumberFormatException ignored) { playerThinkMs = 5000; }
            playerThinkMs = Math.max(0, Math.min(30000, playerThinkMs));
        }
        start();
    }

    private void report(String line) {
        var bundle = new Bundle();
        bundle.putString("stream", line + "\n");
        sendStatus(0, bundle);
    }

    @Override public void onStart() {
        int result = Activity.RESULT_CANCELED;
        try {
            if (!code.matches("[0-9]{4}") || !instance.matches("[a-f0-9]{14}")) throw new IllegalArgumentException("Bad test invitation");
            runOnMainSync(() -> {
                authority = new RoomAuthority(code, TableGame.GOMOKU, 2, playerRoom ? "北窗棋友" : "联机验收房主", false, "p1",
                        SystemClock::elapsedRealtime, () -> 4, instance, value -> { state = value; return Unit.INSTANCE; });
                if (playerRoom) {
                    lan = new LanTransport(getTargetContext(), this, addresses -> {
                        if (!addresses.isEmpty()) {
                            var address = addresses.get(0);
                            var invitation = "kboard://room/" + code + "/lan/" + instance;
                            report("PLAYER_CODE " + code);
                            report("PLAYER_INVITE " + invitation);
                            report("PLAYER_LAN_LINK " + invitation + "?endpoint=" + android.net.Uri.encode(address.getAddress()));
                            report("PLAYER_LOCAL_LINK " + invitation + "?endpoint=127.0.0.1%3A" + address.getPort());
                            report("PLAYER_THINK_MS " + playerThinkMs);
                        }
                        return Unit.INSTANCE;
                    }, warning -> { report("PLAYER_DISCOVERY " + warning); return Unit.INSTANCE; });
                } else if (direct) {
                    Context offline = new ContextWrapper(getTargetContext()) {
                        @Override public Object getSystemService(String name) {
                            return Context.NSD_SERVICE.equals(name) ? null : super.getSystemService(name);
                        }
                    };
                    lan = new LanTransport(offline, this, addresses -> {
                        if (addresses.isEmpty()) { failure("Cannot read the Android listener port"); return Unit.INSTANCE; }
                        String endpoint = "127.0.0.1%3A" + addresses.get(0).getPort();
                        report("QA_DIRECT kboard://room/" + code + "/lan/" + instance + "?endpoint=" + endpoint);
                        report("QA_ADDRESS kboard://room/direct?endpoint=" + endpoint);
                        return Unit.INSTANCE;
                    }, warning -> { report("QA_NSD disabled"); return Unit.INSTANCE; });
                } else lan = new LanTransport(getTargetContext(), this);
                authority.refresh();
                authority.handle(null, new Request.Ready(true));
                lan.host(code, TableGame.GOMOKU, instance);
                if (!direct && !playerRoom) report("QA_INVITE kboard://room/" + code + "/lan/" + instance);
            });
            if (playerRoom && !seated.await(25, TimeUnit.MINUTES)) throw new IllegalStateException("No player joined within 25 minutes");
            if (!finished.await(playerRoom ? 25 : 12, TimeUnit.MINUTES)) throw new IllegalStateException("The guest session did not finish in time");
            if (failure != null) throw new IllegalStateException(failure);
            if (playerRoom) {
                if (!sawWhite || finalTable == null) throw new AssertionError("No white move was received");
            } else {
                if (!"KB2|GOMOKU|2|0:p7,7|1:p7,8|1:r".equals(finalTable)) throw new AssertionError("Unexpected table " + finalTable);
                if (admissions != 1 || !explicitLeave) throw new AssertionError("The guest did not hold the same seat until explicitly leaving");
                report("QA_CONTINUITY admissions=1 explicit_departure=true");
            }
            result = Activity.RESULT_OK;
        } catch (Throwable error) {
            failure = error.toString();
        } finally {
            runOnMainSync(() -> {
                main.removeCallbacksAndMessages(null);
                if (lan != null) lan.close();
                if (authority != null) authority.close();
            });
            var report = new Bundle();
            String label = playerRoom ? "independent player room" : "independent Android LAN host";
            report.putString("stream", result == Activity.RESULT_OK ? "\nPASS " + label + " " + finalTable + "\n" : "\nFAIL " + failure + "\n");
            finish(result, report);
        }
    }

    @Override public void found(NearbyRoom room) {}
    @Override public void lost(String id) {}
    @Override public void opened(RoomLink link) { authority.issueChallenge(link); }

    @Override public void received(RoomLink link, byte[] bytes) {
        try {
            Request command = RoomWire.INSTANCE.request(bytes);
            if (command == null) throw new IllegalStateException("Invalid packet");
            int before = state.getTable() == null ? -1 : state.getTable().getRevision();
            if (command == Request.Identify.INSTANCE && !authority.connected(link)) {
                if (state.getMembers().size() != 1) throw new AssertionError("Reviewing a bare address occupied a seat");
                authority.identify(link);
                identified = true;
                report("QA_REVIEW room identity returned; only the host is seated");
            } else if (command instanceof Request.Join) {
                authority.connect(link, (Request.Join) command);
                if (authority.connected(link)) {
                    admissions++;
                    if (!playerRoom) {
                        if (admissions != 1) throw new AssertionError("The guest signed in again while navigating");
                        auditGuest = link;
                    }
                    report(playerRoom ? "PLAYER_ARRIVED" : "QA_GUEST joined by production " +
                            (direct ? (identified ? "confirmed direct TCP" : "scoped direct TCP") : "NSD and TCP"));
                    for (SeatInfo player : state.getMembers()) {
                        if (player.getSeat() == 1 && player.getConnected()) seated.countDown();
                    }
                }
            } else {
                if (!playerRoom && command == Request.Leave.INSTANCE && link == auditGuest) {
                    if (finalTable == null) throw new AssertionError("The guest left while the round was still active");
                    explicitLeave = true;
                }
                authority.handle(link, command);
            }
            if (state.getCanStart()) authority.start();
            TableSession table = state.getTable();
            if (table == null) return;
            if (playerRoom) {
                if (command instanceof Request.Play && table.getRevision() > before) {
                    if (((Request.Play) command).getAction() instanceof TableAction.Place) sawWhite = true;
                    report("PLAYER_WHITE " + table.encode());
                }
                if (command == Request.Leave.INSTANCE && sawWhite) {
                    finalTable = table.encode();
                    report("PLAYER_LEFT " + finalTable);
                    finished.countDown();
                } else respondToPlayer(table);
                return;
            }
            if (!table.getFinished() && table.getRevision() == 0) {
                authority.handle(null, new Request.Play(authority.getMatchId(), 0, new TableAction.Place(7, 7)));
                report("QA_BLACK " + state.getTable().encode());
            }
            if (!table.getFinished() && table.getRevision() == 2 && !sawWhite) {
                sawWhite = true;
                report("QA_WHITE " + table.encode());
            }
            if (table.getFinished() && finalTable == null) {
                finalTable = table.encode();
                report("QA_WINNER " + table.getWinnerSeat() + " " + finalTable);
                main.postDelayed(finished::countDown, 80000);
            }
            if (command == Request.Leave.INSTANCE && finalTable != null) finished.countDown();
        } catch (Throwable error) { failure(error.toString()); }
    }

    private void respondToPlayer(TableSession table) {
        if (table.getFinished()) {
            if (finalTable == null) {
                finalTable = table.encode();
                report("PLAYER_RESULT winner=" + table.getWinnerSeat() + " " + finalTable);
                main.postDelayed(finished::countDown, 80000L);
            }
            return;
        }
        if (state.getPaused() || table.getTurnSeat() != 0 || pendingBlack == table.getRevision()) return;
        int revision = table.getRevision();
        pendingBlack = revision;
        main.postDelayed(() -> {
            pendingBlack = -1;
            try {
                if (state.getPaused() || state.getTable() != table || table.getRevision() != revision) return;
                var point = black.chooseMove(table.getGomoku());
                if (point == null) throw new IllegalStateException("No legal reply for black");
                authority.handle(null, new Request.Play(authority.getMatchId(), revision, new TableAction.Place(point.getRow(), point.getColumn())));
                if (table.getRevision() != revision + 1) throw new IllegalStateException("Black reply was not accepted");
                report("PLAYER_BLACK " + table.encode());
                if (table.getFinished()) respondToPlayer(table);
            } catch (Throwable error) { failure(error.toString()); }
        }, playerThinkMs);
    }

    @Override public void closed(RoomLink link) {
        authority.disconnect(link);
        if (!playerRoom && link == auditGuest && !explicitLeave) {
            failure("The guest connection closed without an explicit departure after the result");
            return;
        }
        if (finalTable != null) finished.countDown();
    }

    @Override public void failure(String message) {
        failure = message;
        report("QA_ERROR " + message);
        seated.countDown();
        finished.countDown();
    }
}
