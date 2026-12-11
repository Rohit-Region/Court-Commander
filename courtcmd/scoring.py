"""How rallies turn into points, games and a match.

Mirrors android/court/.../Scoring.kt and Match.kt: the rules replay the whole
list of rally winners, so a Match never has to patch state and undo is exact.
"""

from dataclasses import dataclass, field
from enum import Enum
from typing import Protocol


class Team(Enum):
    A = "A"
    B = "B"

    @property
    def other(self) -> "Team":
        return Team.B if self is Team.A else Team.A

    def __str__(self) -> str:
        return self.value


@dataclass(frozen=True)
class GameScore:
    a: int
    b: int

    def of(self, t: Team) -> int:
        return self.a if t is Team.A else self.b

    def add(self, t: Team) -> "GameScore":
        return GameScore(self.a + 1, self.b) if t is Team.A else GameScore(self.a, self.b + 1)

    @property
    def winner(self) -> Team | None:
        """The winner under badminton rules; other sports ask their ScoringRules."""
        return BADMINTON_SCORING.game_winner(self)

    def __str__(self) -> str:
        return f"{self.a}-{self.b}"


@dataclass(frozen=True)
class MatchState:
    finished: tuple[GameScore, ...]
    current: GameScore
    server: Team
    serve_from_right: bool
    winner: Team | None
    note: str | None  # what the umpire would say now, if anything
    server_number: int | None = None  # 1 or 2 in pickleball doubles; None otherwise
    # A finished score alone does not say who won under every rule set.
    game_winners: tuple[Team, ...] | None = field(default=None)

    def __post_init__(self):
        object.__setattr__(self, "finished", tuple(self.finished))
        if self.game_winners is None:
            winners = tuple(w for w in (g.winner for g in self.finished) if w is not None)
        else:
            winners = tuple(self.game_winners)
        object.__setattr__(self, "game_winners", winners)

    def games_won(self, t: Team) -> int:
        return sum(1 for w in self.game_winners if w is t)


class ScoringRules(Protocol):
    def game_winner(self, score: GameScore) -> Team | None: ...

    def replay(self, rallies: list[Team], first_server: Team, games: int) -> MatchState: ...


class BadmintonScoring:
    """BWF rally scoring: every rally scores, games to 21."""

    def game_winner(self, score: GameScore) -> Team | None:
        """21 points, but from 20-all a two-point lead is needed, and 30 always wins."""
        a, b = score.a, score.b
        if a == 30 or (a >= 21 and a - b >= 2):
            return Team.A
        if b == 30 or (b >= 21 and b - a >= 2):
            return Team.B
        return None

    def replay(self, rallies, first_server: Team, games: int) -> MatchState:
        needed = games // 2 + 1
        finished: list[GameScore] = []
        game = GameScore(0, 0)
        server = first_server
        note = None

        def won(t):
            return sum(1 for g in finished if g.winner is t)

        for t in rallies:
            game = game.add(t)
            server = t  # the rally winner always serves next
            note = None
            deciding = len(finished) == games - 1
            if game.of(t) == 11 and game.of(t.other) < 11:
                note = "Interval: change ends" if deciding else "Interval"
            w = self.game_winner(game)
            if w is not None:
                finished.append(game)
                game = GameScore(0, 0)
                server = w  # the game winner serves first in the next game
                note = None if won(w) >= needed else f"Game to {w.value}: change ends"
            if won(Team.A) >= needed or won(Team.B) >= needed:
                break
        winner = next((t for t in Team if won(t) >= needed), None)
        if winner is None and note is None:
            note = self._point_note(game, finished, needed)
        return MatchState(finished, game, server, game.of(server) % 2 == 0, winner, note)

    def _point_note(self, game, finished, needed) -> str | None:
        for t in Team:
            if self.game_winner(game.add(t)) is t:
                would_win_match = sum(1 for g in finished if g.winner is t) + 1 >= needed
                return ("Match point " if would_win_match else "Game point ") + str(t)
        return None


BADMINTON_SCORING = BadmintonScoring()


class PickleballScoring:
    """USA Pickleball side-out scoring: only the serving side scores, games to
    points_to_win with a two-point lead and no cap.

    In doubles both partners serve before the serve passes (server 1, then
    server 2), except at the start of each game, where the first serving side
    gets only one server; that is why the opening call is "0-0-2". Each side out
    starts from the right court, and the server switches court after every point.
    Ends change after each game and, in the deciding game, when a side first
    reaches half the target (6 in a game to 11).
    """

    def __init__(self, doubles: bool = True, points_to_win: int = 11):
        self.doubles = doubles
        self.points_to_win = points_to_win

    def game_winner(self, score: GameScore) -> Team | None:
        a, b = score.a, score.b
        if a >= self.points_to_win and a - b >= 2:
            return Team.A
        if b >= self.points_to_win and b - a >= 2:
            return Team.B
        return None

    def replay(self, rallies, first_server: Team, games: int) -> MatchState:
        needed = games // 2 + 1
        half = (self.points_to_win + 1) // 2
        finished: list[GameScore] = []
        winners: list[Team] = []
        game = GameScore(0, 0)
        opener = first_server
        server = opener
        number = self._opening_number()
        from_right = True
        note = None
        for t in rallies:
            note = None
            if t is server:
                game = game.add(t)
                from_right = not from_right
                deciding = len(finished) == games - 1
                if deciding and game.of(t) == half and game.of(t.other) < half:
                    note = "Change ends"
            elif self.doubles and number == 1:
                # The partner serves from the court they are standing in, the other one.
                number = 2
                from_right = not from_right
            else:
                server = server.other
                number = 1
                # A singles server stands on the side of their score's parity.
                from_right = self.doubles or game.of(server) % 2 == 0
            w = self.game_winner(game)
            if w is not None:
                finished.append(game)
                winners.append(w)
                game = GameScore(0, 0)
                # The side that received first in this game serves first in the next.
                opener = opener.other
                server = opener
                number = self._opening_number()
                from_right = True
                note = None if winners.count(w) >= needed else f"Game to {w.value}: change ends"
            if any(winners.count(t2) >= needed for t2 in Team):
                break
        winner = next((t for t in Team if winners.count(t) >= needed), None)
        if winner is None and note is None:
            note = self._point_note(game, server, winners, needed)
        return MatchState(finished, game, server, from_right, winner, note,
                          server_number=number if self.doubles else None, game_winners=winners)

    def score_call(self, state: MatchState) -> str:
        """The score as the server calls it: serving side's score first, then the receivers', then the server number."""
        parts = [state.current.of(state.server), state.current.of(state.server.other), state.server_number]
        return "-".join(str(p) for p in parts if p is not None)

    def _opening_number(self) -> int:
        return 2 if self.doubles else 1

    def _point_note(self, game, server, winners, needed) -> str | None:
        # Only the serving side can win the next point, so only it can be on game point.
        if self.game_winner(game.add(server)) is not server:
            return None
        would_win_match = winners.count(server) + 1 >= needed
        return ("Match point " if would_win_match else "Game point ") + str(server)


class Match:
    """A match under some ScoringRules: best of `games` games. Only the order of
    rally winners is stored, so the state is always recomputed rather than patched."""

    def __init__(self, first_server: Team = Team.A, games: int = 3, rules: ScoringRules = BADMINTON_SCORING):
        self._first_server = first_server
        self._games = games
        self._rules = rules
        self._rallies: list[Team] = []

    @property
    def state(self) -> MatchState:
        return self._rules.replay(self._rallies, self._first_server, self._games)

    @property
    def rallies_played(self) -> int:
        return len(self._rallies)

    def point(self, team: Team) -> None:
        """Records that team won the rally; ignored once the match is over."""
        if self.state.winner is None:
            self._rallies.append(team)

    def undo(self) -> bool:
        if not self._rallies:
            return False
        self._rallies.pop()
        return True
