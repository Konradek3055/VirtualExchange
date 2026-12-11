"""Dane dla BotBrainTest (mózg botów offline = serwer).

    cd backend && python ../tools/bot_brain_expected.py > ../android/app/src/test/resources/bot_brain_expected.json
"""
import itertools
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "backend"))
from app import bot_brain as B  # noqa: E402

cases = []
for persona, last, avg, weight, ref, trend, mood in itertools.product(
        range(4), (88.0, 96.9, 101.0, 104.5, 111.0, 131.0), (100.0, 0.0), (0.05, 0.17, 0.3, 0.5),
        (100.0, 0.0), (-0.02, 0.01), (None, 20.0, 80.0)):
    d = B.manage(persona, last, avg, 5.0, weight, ref, trend, mood)
    cases.append(dict(persona=persona, last=last, avg=avg, weight=weight, ref=ref, trend=trend, mood=mood,
                      out=d, allow=B.allow_buy(persona, weight)))
costs = [[a, h, s, q, p, B.update_cost(a, h, s, q, p)] for a, h, s, q, p in
         [(0.0, 0.0, "buy", 2, 10), (10.0, 2.0, "buy", 2, 20), (15.0, 4.0, "sell", 1, 30), (15.0, 3.0, "sell", 3, 30),
          (12.5, 1.5, "buy", 0.25, 9.75)]]
print(json.dumps(dict(cases=cases, costs=costs)))
