package com.kc.board.net;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import com.kc.board.shared.table.TableAction;
import com.kc.board.shared.table.TableGame;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

/** Checks the actual Android TCP controller in a separate application without a discovery service or any activities. */
public final class DirectChecks extends Instrumentation {
    private RoomController host;
    private RoomController guest;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    private Context noDiscovery(String profile) {
        return new ContextWrapper(getTargetContext()) {
            @Override public Context getApplicationContext() { return this; }
            @Override public Object getSystemService(String name) {
                return Context.NSD_SERVICE.equals(name) ? null : super.getSystemService(name);
            }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return super.getSharedPreferences(profile + "." + name, mode);
            }
        };
    }

    private <T> T read(Callable<T> fn) throws Exception {
        FutureTask<T> job = new FutureTask<>(fn);
        runOnMainSync(job);
        return job.get();
    }

    private void await(String label, Callable<Boolean> check) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 18000;
        do {
            if (read(check)) {
                Bundle status = new Bundle();
                status.putString("stream", "PASS " + label + "\n");
                sendStatus(0, status);
                return;
            }
            SystemClock.sleep(70);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError(label + " / " + read(() -> guest.getState().getPhase() + " / " + guest.getState().getMessage()));
    }

    @Override public void onStart() {
        int result = Activity.RESULT_CANCELED;
        String summary;
        try {
            String prefix = "direct." + SystemClock.elapsedRealtimeNanos();
            runOnMainSync(() -> {
                host = new RoomController(noDiscovery(prefix + ".host"));
                guest = new RoomController(noDiscovery(prefix + ".guest"));
                host.host(NearbyTransport.LAN, TableGame.GOMOKU, 2, "主", false, "p0");
            });
            await("host bound and advertised a real interface with NSD unavailable", () -> !host.getLanEndpoints().isEmpty());
            LanEndpoint destination = read(() -> host.getLanEndpoints().get(0));
            String code = read(() -> host.getState().getRoomCode());
            String instance = read(() -> host.getState().getInstance());
            String wrong = (instance.startsWith("0") ? "1" : "0") + instance.substring(1);
            runOnMainSync(() -> guest.joinDirect(destination, code, wrong, "客", false, "p1"));
            await("incorrect scoped instance refused before seating", () -> guest.getState().getPhase() == RoomPhase.IDLE
                    && guest.getState().getMessage().contains("身份") && host.getState().getMembers().size() == 1);
            runOnMainSync(() -> guest.joinDirect(destination, "", "", "客", false, "p1"));
            await("manual address displays the actual code and instance without allocating a seat", () ->
                    guest.getDirectOffer() != null && code.equals(guest.getDirectOffer().getId())
                    && instance.equals(guest.getDirectOffer().getInstance()) && host.getState().getMembers().size() == 1);
            runOnMainSync(guest::confirmDirectRoom);
            await("explicit confirmation completed the signed white-seat handshake", () ->
                    guest.getState().getMySeat() == 1 && host.getState().getMembers().size() == 2);
            runOnMainSync(() -> { host.setReady(true); guest.setReady(true); });
            await("both participants initialized a table", () -> host.getState().getTable() != null && guest.getState().getTable() != null);
            runOnMainSync(() -> host.submit(new TableAction.Place(7, 7)));
            await("guest received black's stone", () -> guest.getState().getRevision() == 1);
            runOnMainSync(() -> guest.submit(new TableAction.Place(7, 8)));
            await("host received white's stone", () -> host.getState().getRevision() == 2 && guest.getState().getRevision() == 2);
            runOnMainSync(() -> guest.submit(TableAction.Resign.INSTANCE));
            String record = "KB2|GOMOKU|2|0:p7,7|1:p7,8|1:r";
            await("host and guest agree on the complete resigned game", () ->
                    record.equals(host.getState().getTable().encode()) && record.equals(guest.getState().getTable().encode()));
            result = Activity.RESULT_OK;
            summary = "\nPASS Android unicast, no NSD, manual confirmation and matching signed result\nfailures=0\n";
        } catch (Throwable error) {
            summary = "\nFAIL " + android.util.Log.getStackTraceString(error) + "\nfailures=1\n";
        } finally {
            runOnMainSync(() -> { if (guest != null) guest.close(); if (host != null) host.close(); });
        }
        Bundle report = new Bundle();
        report.putString("stream", summary);
        finish(result, report);
    }
}
