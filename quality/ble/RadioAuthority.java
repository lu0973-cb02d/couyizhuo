package com.kc.board.net;

import com.kc.board.shared.table.TableAction;
import com.kc.board.shared.table.TableGame;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicReference;
import kotlin.Unit;

/** Runs the application's Kotlin room authority and chess rules at the other end of a virtual GATT link. */
public final class RadioAuthority {
    public static void main(String[] args) throws Exception {
        var state = new AtomicReference<RoomState>();
        var room = new RoomAuthority(args[0], TableGame.GOMOKU, 2, "蓝牙甲", false, "p1",
                () -> System.nanoTime() / 1_000_000, () -> 4, args[1], current -> {
                    state.set(current);
                    return Unit.INSTANCE;
                });
        var link = new RoomLink() {
            public void send(byte[] bytes) { System.out.println("F " + HexFormat.of().formatHex(bytes)); }
            public void close() { System.out.println("CLOSED"); }
        };
        room.refresh();
        room.handle(null, new Request.Ready(true));
        boolean guestResigns = args.length == 3 && args[2].equals("guest");
        try (var lines = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line = lines.readLine()) != null;) {
                if (line.equals("S")) {
                    room.issueChallenge(link);
                } else if (line.startsWith("R ")) {
                    var command = RoomWire.INSTANCE.request(HexFormat.of().parseHex(line.substring(2)));
                    if (command == null) throw new IllegalStateException("Unrecognized request");
                    if (command instanceof Request.Join join) room.connect(link, join);
                    else room.handle(link, command);
                    if (state.get().getCanStart()) room.start();
                    var table = state.get().getTable();
                    if (table != null && !table.getFinished()) {
                        if (table.getRevision() == 0)
                            room.handle(null, new Request.Play(room.getMatchId(), 0, new TableAction.Place(7, 7)));
                        else if (table.getRevision() == 2 && !guestResigns)
                            room.handle(null, new Request.Play(room.getMatchId(), 2, TableAction.Resign.INSTANCE));
                    }
                    if (command == Request.Leave.INSTANCE && state.get().getTable() != null) {
                        var finalState = state.get().getTable();
                        if (!finalState.getFinished() || finalState.getWinnerSeat() != (guestResigns ? 0 : 1)) throw new AssertionError("Unfinished game");
                        System.out.println("PASS " + finalState.encode());
                        return;
                    }
                } else if (line.equals("D")) {
                    var finalState = state.get().getTable();
                    if (finalState == null || !finalState.getFinished() || finalState.getWinnerSeat() != (guestResigns ? 0 : 1))
                        throw new AssertionError("Radio disconnected before the game ended");
                    System.out.println("PASS " + finalState.encode());
                    return;
                }
                System.out.flush();
            }
        }
    }
}
