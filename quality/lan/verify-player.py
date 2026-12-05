#!/usr/bin/env python3
"""Replay the two independent Android players' recorded placements without the application's rules engine."""
import argparse
from pathlib import Path
import re


def winning_run(stones, square, side):
    row, column = square
    for dy, dx in ((0, 1), (1, 0), (1, 1), (1, -1)):
        line = [square]
        for direction in (-1, 1):
            y, x = row + dy * direction, column + dx * direction
            while stones.get((y, x)) == side:
                if direction < 0:
                    line.insert(0, (y, x))
                else:
                    line.append((y, x))
                y += dy * direction
                x += dx * direction
        if len(line) >= 5:
            return line
    return []


def replay(log):
    stones = {}
    journal = []
    line = []
    finished = False
    winner = None
    recorded_result = False
    for color, ending, encoded in re.findall(
            r"^INSTRUMENTATION_STATUS: stream=PLAYER_(BLACK|WHITE|RESULT|LEFT)(?: winner=(0|1|null))? (KB2\|GOMOKU\|2\|[^\r\n]+)$",
            log, re.MULTILINE):
        steps = encoded.split("|")[3:]
        if color in ("RESULT", "LEFT"):
            if steps != journal:
                raise ValueError("The room's terminal roster and its move history differ")
            if color == "RESULT":
                reported = None if ending == "null" else int(ending)
                if not finished or reported != winner:
                    raise ValueError("The independently calculated result differs from the room's result")
                recorded_result = True
            continue
        if finished or steps[:-1] != journal:
            raise ValueError("A journal step is missing, duplicated, or follows the end of the game")
        journal = steps
        match = re.fullmatch(r"([01]):(r|p([0-9]+),([0-9]+))", steps[-1])
        if not match:
            raise ValueError("Invalid Gomoku action")
        side = int(match[1])
        if side != (0 if color == "BLACK" else 1):
            raise ValueError("The recording describes an action by the wrong side")
        if match[2] == "r":
            winner, finished = 1 - side, True
            continue
        square = (int(match[3]), int(match[4]))
        if side != len(stones) % 2 or square in stones or not all(0 <= n < 15 for n in square):
            raise ValueError("Illegal turn, repeated point, or out-of-board point")
        stones[square] = side
        line = winning_run(stones, square, side)
        if line:
            winner, finished = side, True
        elif len(stones) == 225:
            finished = True
    if not journal or 1 not in stones.values() or (finished and not recorded_result):
        raise ValueError("The transcript has no white placement or a complete result is missing")
    if not finished and "INSTRUMENTATION_STATUS: stream=PLAYER_LEFT " not in log:
        raise ValueError("The player is still playing or the transcript is incomplete")
    if not finished:
        state = "player left"
    elif winner is None:
        state = "draw"
    else:
        state = ("black", "white")[winner]
    names = " ".join(chr(65 + x) + str(y + 1) for y, x in line) or "none"
    print("placements=" + str(len(stones)))
    print("black=" + str(sum(value == 0 for value in stones.values())))
    print("white=" + str(sum(value == 1 for value in stones.values())))
    print("outcome=" + state)
    print("line=" + names)
    print("PASS every move advanced one step, followed the turn order and occupied a unique legal intersection")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("transcript", type=Path)
    args = parser.parse_args()
    replay(args.transcript.read_text(encoding="utf-8"))
