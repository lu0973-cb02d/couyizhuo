import com.kc.board.shared.table.TableAction;
import com.kc.board.shared.table.TableGame;
import com.kc.board.shared.table.TableSession;
import java.util.Arrays;
import java.util.Locale;

/** Wall-clock latency on the current JVM. Run after :shared:desktopJar. */
public final class ComputerBenchmark {
    private static TableSession opening(TableGame game) {
        TableSession table = new TableSession(game, 2);
        TableAction[] sequence = game == TableGame.GOMOKU
            ? new TableAction[]{new TableAction.Place(7,7), new TableAction.Place(7,8),
              new TableAction.Place(8,7), new TableAction.Place(9,7),
              new TableAction.Place(6,6), new TableAction.Place(8,8)}
            : new TableAction[]{new TableAction.Move(0,6,0,5), new TableAction.Move(0,3,0,4),
              new TableAction.Move(1,9,2,7), new TableAction.Move(7,0,6,2)};
        for (TableAction move : sequence) {
            if (!table.apply(move, table.getTurnSeat())) throw new AssertionError("invalid fixture");
        }
        return table;
    }

    public static void main(String[] args) {
        for (TableGame game : new TableGame[]{TableGame.GOMOKU, TableGame.XIANGQI}) {
            TableSession table = opening(game);
            for (int level = 0; level < 3; level++) {
                table.aiAction(level);
                long[] elapsed = new long[9];
                for (int i = 0; i < elapsed.length; i++) {
                    long begin = System.nanoTime();
                    if (table.aiAction(level) == null) throw new AssertionError("missing move");
                    elapsed[i] = System.nanoTime() - begin;
                }
                Arrays.sort(elapsed);
                System.out.printf(Locale.ROOT, "%s level %d, median %.2f ms, maximum %.2f ms (9 decisions)%n",
                    game, level + 1, elapsed[4] / 1e6, elapsed[8] / 1e6);
            }
        }
    }
}
