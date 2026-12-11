"""The Python twin of the phone's yellow-shuttle tracker gives the phone's answers."""
import numpy as np
import cv2

from courtcmd import yellow


def test_only_the_yellow_shuttle_is_found():
    # Wooden floor, a yellow shuttle, a white shirt patch and a big yellow sign.
    ycc = np.zeros((1080, 1920, 3), np.uint8); ycc[...] = (120, 146, 110)
    ycc[296:305, 596:605] = (215, 113, 84)
    ycc[495:506, 1195:1206] = (230, 128, 128)
    ycc[140:260, 1440:1560] = (210, 113, 84)
    found = yellow.detect(cv2.cvtColor(ycc, cv2.COLOR_YCrCb2BGR))
    assert len(found) == 1
    assert abs(found[0].u - 600) < 3 and abs(found[0].v - 300) < 3
    assert found[0].dark == 0


def test_racket_swings_are_not_flights_but_a_real_flight_is():
    rnd = np.random.default_rng(4)
    sc = yellow.ShuttleChains(240.0)
    for i in range(400):
        c = []
        k = i % 80
        if k < 30:
            a = np.pi * k / 45
            c.append(yellow.Candidate(1000 + 100 * np.cos(a) + rnd.uniform(-4, 4), 600 + 100 * np.sin(a) + rnd.uniform(-4, 4), 30, 0.08, 0.25, luma=185.0, cr=127.0))
        if 300 <= i <= 360:
            c.append(yellow.Candidate(200.0 + 12 * (i - 300), 300.0 + 4 * (i - 300) + 0.05 * (i - 300) ** 2, 60, 0.4, 0.05, luma=210.0, cr=114.0))
        sc.add(i, c)
    flights = sc.flights()
    assert len(flights) == 1 and flights[0].frames[0] >= 300


def test_a_still_speck_is_never_a_flight():
    sc = yellow.ShuttleChains(240.0)
    for i in range(100):
        sc.add(i, [yellow.Candidate(500.0, 500.0, 20, 0.4, 0.0, luma=210.0, cr=114.0)])
    assert sc.flights() == []


def _spot(u, v):
    return yellow.Candidate(u, v, 60, 0.4, 0.05, luma=210.0, cr=114.0)


def test_a_flight_that_ends_on_the_floor_counts_and_keeps_its_landing():
    rnd = np.random.default_rng(7)
    sc = yellow.ShuttleChains(240.0)
    for i in range(450):
        if i <= 150:
            c = [_spot(300.0 + 10 * (i - 50), 400.0 + 4 * (i - 50))] if i >= 50 else []
        else:
            c = [_spot(1300.0 + rnd.uniform(-0.3, 0.3), 800.0 + rnd.uniform(-0.3, 0.3))]
        sc.add(i, c)
    assert len(sc.flights()) == 1
    t = sc.track()
    assert t.frames[0] == 50 and t.frames[-1] > 400


def test_the_flight_handed_to_line_calling_is_the_one_that_landed():
    sc = yellow.ShuttleChains(240.0)
    for i in range(600):
        c = []
        if 20 <= i <= 160:
            c.append(_spot(200.0 + 11 * (i - 20), 900.0 - 5 * (i - 20)))
        if 300 <= i <= 380:
            c.append(_spot(1500.0 - 9 * (i - 300), 300.0 + 6 * (i - 300)))
        if i > 380:
            c.append(_spot(780.0, 780.0))
        sc.add(i, c)
    assert len(sc.flights()) == 2
    assert sc.track().frames[0] == 300


def test_the_pause_at_the_top_of_a_lob_is_not_a_landing():
    from courtcmd.detect import rest_index
    v = [600.0 - 5 * i if i < 60 else 300.0 + 0.1 * (i - 60) if i < 70 else 301.0 + 4 * (i - 70) if i < 150
         else 621.0 + 0.2 * ((i % 2) - 0.5) for i in range(230)]
    assert rest_index(list(range(230)), [900.0] * 230, v, 240.0, 1.0) == 150

