"""The rally story on synthetic shots filmed by a known camera."""

import numpy as np

from courtcmd import camera, physics, rally
from courtcmd.sport import BADMINTON

SIZE = (1920, 1080)
CAM = camera.look_at([3.05, -3.0, 2.2], [3.05, 7.0, 0.0], SIZE, 75.0)
CORNERS = CAM.project(np.array([[x, y, 0.0] for x, y in [(0, 0), (BADMINTON.width, 0), (BADMINTON.width, BADMINTON.length), (0, BADMINTON.length)]]))
F = CAM.K[0, 0]


def filmed(p0, v0, fps=240.0, until=None, rest_frames=0):
    """The shot as the camera sees it, up to `until` seconds (or the floor), then lying still."""
    t_end = until if until is not None else physics.floor_contact(p0, v0)[0]
    ts = np.arange(0, t_end, 1 / fps)
    pts, _ = physics.simulate(p0, v0, ts)
    uv = CAM.project(pts)
    frames = list(range(len(ts)))
    u, v = list(uv[:, 0]), list(uv[:, 1])
    for k in range(rest_frames):
        frames.append(frames[-1] + 1); u.append(u[-1]); v.append(v[-1])
    return rally.Shot2D(frames, u, v)


def tell(shot, fps=240.0):
    return rally.story([shot], CORNERS, SIZE, fps, focal_px=F)


def test_a_landing_seen_at_rest_is_called_with_its_shot_measured():
    # A clear from the far baseline to the middle of the near court.
    s = tell(filmed([3.0, 12.5, 2.4], [0.5, -20.0, 8.0], rest_frames=120))
    assert s.how == 'seen' and s.ending == 'in'
    shot = s.shots[-1]
    assert abs(shot.speed_kmh - np.linalg.norm([0.5, -20.0, 8.0]) * 3.6) < 5
    assert shot.apex_m > 3 and shot.net_clearance_m > 0


def test_a_landing_lost_low_and_falling_is_predicted():
    p0, v0 = [3.0, 12.0, 2.5], [0.4, -14.0, 2.0]
    t_floor = physics.floor_contact(p0, v0)[0]
    s = tell(filmed(p0, v0, until=t_floor - 0.15))
    assert s.how == 'predicted' and s.ending == 'in'


def test_a_shot_into_the_net_is_said_to_be():
    # A flat push from the near court that drops into the tape: lost just before the net.
    p0, v0 = [3.0, 4.0, 1.2], [0.0, 9.0, 1.5]
    pts, _ = physics.simulate(p0, v0, np.arange(0, 0.8, 1 / 240))
    before = int(np.argmax(pts[:, 1] >= BADMINTON.net_y - 0.4))
    assert pts[np.argmax(pts[:, 1] >= BADMINTON.net_y), 2] < 1.52  # the set-up really meets the net
    s = tell(filmed(p0, v0, until=before / 240))
    assert s.ending == 'net'


def test_a_shot_lost_high_is_not_guessed():
    p0, v0 = [3.0, 3.0, 2.0], [0.0, 12.0, 14.0]
    s = tell(filmed(p0, v0, until=0.5))
    assert s.ending is None and s.how == 'unseen'


def test_hits_split_one_track_into_shots():
    a = filmed([3.0, 12.0, 2.6], [0.0, -12.0, 1.0], until=0.4)
    # The reply from where the first was hit: a sharp turn back up the court.
    pts, _ = physics.simulate([3.0, 12.0 - 4.5, 1.6], [0.0, 12.0, 6.0], np.arange(0, 0.4, 1 / 240))
    uv = CAM.project(pts)
    n = len(a.frames)
    track = rally.Shot2D(a.frames + [n + i for i in range(len(uv))], a.u + list(uv[:, 0]), a.v + list(uv[:, 1]))
    parts = rally.split_at_hits(track.frames, track.u, track.v)
    assert len(parts) == 2


def test_shot_names_match_the_app_rules():
    net = rally.BADMINTON.net_y
    assert rally.shot_kind((3, 2.5, 2.6), (3, net + 3), 220, -14, 2.6) == 'smash'
    assert rally.shot_kind((3, 1.5, 2.5), (3, net + 1.5), 70, -3, 2.5) == 'drop'
    assert rally.shot_kind((3, net - 1.5, 0.7), (3, net + 6), 80, 50, 6.5) == 'lift'
    assert rally.shot_kind((3, net - 1.0, 0.9), (3, net + 1), 20, 30, 1.8) == 'net shot'
    assert rally.shot_kind((3, net + 3, 2.6), (3, 2), 220, -14, 2.6) is None


def test_a_touch_that_drops_on_the_touchers_own_side_loses_them_the_rally():
    # A clear from the near court coming down deep in the far half...
    clear = filmed([1.5, 1.5, 1.2], [3.0, 19.0, 16.0], until=0.9)
    # ...touched by the far player and dropped dead in front of them: too slow to be a shot, then still.
    drop = filmed([3.0, 8.5, 0.4], [0.0, 0.0, -1.0], rest_frames=96)
    start = clear.frames[-1] + 30
    drop = rally.Shot2D([start + f for f in drop.frames], drop.u, drop.v)
    s = rally.story([clear, drop], CORNERS, SIZE, 240.0, focal_px=F)
    assert s.ending == 'own side' and s.how == 'seen'
    assert abs(s.landing[1] - 8.5) < 0.3
    assert s.winner('A') == 'A'


def test_the_rally_goes_against_whoever_failed():
    near, far = 2.0, 11.0
    assert rally.winner('net', None, far, 'A') == 'A'
    assert rally.winner('net', None, near, 'A') == 'B'
    assert rally.winner('net', None, None, 'A') is None
    assert rally.winner('own side', far - 1, far, 'A') == 'A'
    assert rally.winner('in', near, far, 'A') == 'B'
    assert rally.winner('out', -0.3, near, 'A') == 'B'
    assert rally.winner('out', -0.3, None, 'A') == 'A'
    assert rally.winner(None, None, near, 'A') is None
