"""Mirrors PickleballScoringTest.kt and MatchTest.kt case for case."""

import pytest

from courtcmd.scoring import GameScore, Match, PickleballScoring, Team

A, B = Team.A, Team.B
doubles = PickleballScoring()
singles = PickleballScoring(doubles=False)


def match(rules: PickleballScoring = doubles, first: Team = A) -> Match:
    return Match(first, 3, rules)


def call(m: Match) -> str:
    return doubles.score_call(m.state)


def score_as(m: Match, t: Team, n: int):
    """Hands the serve to t through faults, then lets them win n rallies on serve."""
    while m.state.server is not t:
        m.point(t)
    for _ in range(n):
        m.point(t)


def play(m: Match, *points):
    for t, n in points:
        for _ in range(n):
            m.point(t)


# --- pickleball ---------------------------------------------------------------

def test_game_is_to_11_win_by_two_with_no_cap():
    assert doubles.game_winner(GameScore(11, 9)) is A
    assert doubles.game_winner(GameScore(11, 10)) is None
    assert doubles.game_winner(GameScore(14, 16)) is B
    assert doubles.game_winner(GameScore(30, 29)) is None
    assert PickleballScoring(points_to_win=15).game_winner(GameScore(15, 13)) is A


def test_game_opens_at_zero_zero_two_and_the_first_fault_is_a_side_out():
    m = match()
    assert call(m) == "0-0-2"
    assert m.state.serve_from_right
    m.point(B)
    assert m.state.server is B
    assert call(m) == "0-0-1"
    assert m.state.serve_from_right


def test_only_the_serving_side_scores():
    m = match()
    m.point(B)  # side out, no point
    assert m.state.current == GameScore(0, 0)
    m.point(B)
    assert m.state.current == GameScore(0, 1)
    assert call(m) == "1-0-1"
    assert not m.state.serve_from_right  # the server switches court after a point


def test_both_partners_serve_before_the_side_out():
    m = match()
    m.point(B)  # opening side out
    m.point(B)
    m.point(A)  # server 1 loses: partner serves from the other court
    assert m.state.server is B
    assert call(m) == "1-0-2"
    assert m.state.serve_from_right
    m.point(A)  # server 2 loses: side out, back to the right court
    assert m.state.server is A
    assert call(m) == "0-1-1"
    assert m.state.serve_from_right


def test_games_swap_the_first_server_and_count_towards_best_of_three():
    m = match()
    score_as(m, A, 11)
    assert m.state.finished == (GameScore(11, 0),)
    assert m.state.games_won(A) == 1
    assert m.state.note == "Game to A: change ends"
    assert m.state.server is B  # B received first, so B serves first now
    assert call(m) == "0-0-2"
    score_as(m, B, 11)
    assert m.state.games_won(B) == 1
    assert m.state.server is A
    score_as(m, A, 5)
    assert m.state.note is None
    score_as(m, A, 1)
    assert m.state.note == "Change ends"  # deciding game, first side to 6
    score_as(m, A, 4)
    assert m.state.note == "Match point A"
    m.point(A)
    assert m.state.winner is A
    played = m.rallies_played
    m.point(B)
    assert m.rallies_played == played


def test_only_the_serving_side_can_be_on_game_point():
    m = match()
    score_as(m, A, 10)
    assert m.state.note == "Game point A"
    m.point(B)  # A's only server at the opening faults
    assert m.state.server is B
    assert m.state.note is None


def test_pickleball_undo_restores_the_exact_state():
    m = match()
    score_as(m, B, 3)
    before = m.state
    m.point(A)
    m.undo()
    assert m.state == before


def test_singles_has_no_server_number_and_serves_from_the_side_of_the_score():
    m = match(singles)
    assert m.state.server_number is None
    assert singles.score_call(m.state) == "0-0"
    m.point(A)
    assert not m.state.serve_from_right  # 1 is odd
    m.point(B)  # one fault is a side out in singles
    assert m.state.server is B
    assert m.state.serve_from_right  # B on 0
    m.point(B)
    m.point(A)
    assert m.state.server is A
    assert not m.state.serve_from_right  # A on 1
    assert singles.score_call(m.state) == "1-1"


# --- badminton ------------------------------------------------------------------

def test_game_ends_at_21_with_two_clear():
    assert GameScore(21, 19).winner is A
    assert GameScore(21, 20).winner is None
    assert GameScore(20, 22).winner is B
    assert GameScore(30, 29).winner is A


def test_rally_winner_serves_from_the_side_of_their_score():
    m = Match(A)
    assert m.state.serve_from_right  # 0 is even
    m.point(B)
    assert m.state.server is B
    assert not m.state.serve_from_right  # B on 1
    m.point(B)
    assert m.state.serve_from_right


def test_interval_at_11_and_change_ends_in_the_decider():
    m = Match()
    play(m, (A, 11))
    assert m.state.note == "Interval"
    play(m, (A, 10))
    assert m.state.finished == (GameScore(21, 0),)
    assert m.state.note == "Game to A: change ends"
    play(m, (B, 21))
    play(m, (B, 11))
    assert m.state.note == "Interval: change ends"


def test_game_winner_serves_first_in_the_next_game():
    m = Match(A)
    play(m, (B, 21))
    assert m.state.server is B
    assert m.state.current == GameScore(0, 0)


def test_match_point_and_match_end():
    m = Match()
    play(m, (A, 21), (A, 20))
    assert m.state.note == "Match point A"
    m.point(A)
    assert m.state.winner is A
    m.point(B)  # ignored after the match
    assert m.rallies_played == 42


def test_badminton_undo_restores_the_exact_state():
    m = Match()
    play(m, (A, 20), (B, 20))
    before = m.state
    m.point(B)
    m.undo()
    assert m.state == before
    m.point(B)
    assert m.state.note == "Game point B"


@pytest.mark.parametrize("rules", [doubles, singles], ids=["doubles", "singles"])
def test_pickleball_game_winners_are_recorded_even_when_the_badminton_rule_would_not_call_it(rules):
    m = match(rules)
    score_as(m, A, 11)
    assert m.state.finished[0].winner is None  # 11-0 is not a badminton game
    assert m.state.game_winners == (A,)
