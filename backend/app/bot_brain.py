"""Wspólny „mózg” botów z osobowością: zarządzanie pozycją (ta sama logika na serwerze i w grze offline).

Sygnał wejścia (kiedy kupić) każdy bot liczy jak dotąd. Mózg pilnuje tego, czego wcześniej brakowało:
  - pamięta średnią cenę zakupu (koszt pozycji) i liczy wynik pozycji,
  - każda osobowość ma własne zasady wyjścia: realizacja zysku, ucięcie straty, wyjście po odwróceniu trendu,
  - pilnuje udziału jednej pozycji w portfelu (dywersyfikacja) – blokuje dokupowanie i tnie za duże pozycje,
  - każda decyzja ma powód po polsku (widoczny w panelu botów).

Kopia 1:1: android/.../local/BotBrain.kt (test zgodności: BotBrainTest, dane: tools/bot_brain_expected.py).
"""
from __future__ import annotations

# Osobowości w kolejności TRADER_PROFILES: 0 wartość, 1 momentum, 2 wieloryb krypto, 3 kwant.
MAX_WEIGHT = (0.25, 0.20, 0.40, 0.15)
OVERWEIGHT_SLACK = 1.2          # tniemy dopiero powyżej 120% limitu – bez przepychania co tick


def max_weight(persona: int) -> float:
    return MAX_WEIGHT[persona] if 0 <= persona < len(MAX_WEIGHT) else 0.2


def allow_buy(persona: int, weight: float) -> bool:
    """Dokupić można tylko poniżej limitu udziału pozycji w portfelu."""
    return weight < max_weight(persona)


def manage(persona: int, last: float, avg_cost: float, pos_qty: float, weight: float, ref: float,
           short_trend: float, mood: float | None) -> dict | None:
    """Decyzja o istniejącej pozycji: {side: "sell", fraction: 0–1, reason} albo None (nic nie robić).

    last – kurs, avg_cost – średnia cena zakupu, weight – udział pozycji w portfelu (0–1), ref – wartość
    odniesienia (wartość fundamentalna albo długa średnia), short_trend – krótki trend (np. −0,02 = −2%),
    mood – nastroje na krypto 0–100 (None dla akcji)."""
    if pos_qty <= 0 or last <= 0:
        return None
    pnl = last / avg_cost - 1.0 if avg_cost > 0 else 0.0
    limit = max_weight(persona)
    if weight > limit * OVERWEIGHT_SLACK:
        return dict(side="sell", fraction=round((weight - limit) / weight, 6), reason="overweight",
                    text=f"Pozycja to {weight * 100:.0f}% portfela (limit {limit * 100:.0f}%) – zmniejszam ryzyko")
    if persona == 0:
        if ref > 0 and last >= ref * 1.10 and pnl > 0:
            return dict(side="sell", fraction=0.5, reason="overvalued",
                        text=f"Kurs {(last / ref - 1) * 100:.0f}% powyżej wartości – realizuję połowę zysku")
    elif persona == 1:
        if pnl <= -0.08:
            return dict(side="sell", fraction=1.0, reason="stop_loss", text=f"Stop-loss: pozycja {pnl * 100:.1f}% – zamykam")
        if pnl >= 0.15:
            return dict(side="sell", fraction=0.5, reason="take_profit", text=f"Zysk {pnl * 100:.1f}% – realizuję połowę")
        if pnl > 0.03 and short_trend < -0.01:
            return dict(side="sell", fraction=1.0, reason="trend_reversal",
                        text=f"Trend się odwrócił ({short_trend * 100:.1f}%) – zamykam z zyskiem {pnl * 100:.1f}%")
    elif persona == 2:
        if mood is not None and mood > 74 and pnl > 0:
            return dict(side="sell", fraction=0.5, reason="greed", text=f"Chciwość na rynku ({mood:.0f}/100) – sprzedaję połowę")
        if pnl >= 0.30:
            return dict(side="sell", fraction=0.5, reason="take_profit", text=f"Zysk {pnl * 100:.0f}% – realizuję połowę")
    elif persona == 3:
        if pnl >= 0.04:
            return dict(side="sell", fraction=1.0, reason="take_profit", text=f"Cel osiągnięty: +{pnl * 100:.1f}% – zamykam")
        if pnl <= -0.03:
            return dict(side="sell", fraction=1.0, reason="stop_loss", text=f"Ucinam stratę {pnl * 100:.1f}%")
    return None


def update_cost(avg_cost: float, held_before: float, side: str, qty: float, price: float) -> float:
    """Średnia cena zakupu po transakcji: zakup uśrednia, sprzedaż jej nie zmienia, pusta pozycja ją zeruje."""
    if side == "buy":
        total = held_before + qty
        return (avg_cost * held_before + price * qty) / total if total > 0 else 0.0
    return avg_cost if held_before - qty > 1e-9 else 0.0


def reconcile(avg_cost: float, tracked_qty: float, held: float, last: float) -> tuple[float, float]:
    """Uzgodnienie zapamiętanej pozycji z saldem (zlecenia z limitem wykonują się później, bez wiadomości do bota):
    przybyło – dokupione po bieżącym kursie, ubyło – sprzedane (średnia bez zmian), zero – pozycja zamknięta."""
    if held <= 1e-9:
        return 0.0, 0.0
    if held > tracked_qty + 1e-9:
        return update_cost(avg_cost if tracked_qty > 0 else 0.0, max(0.0, tracked_qty), "buy", held - tracked_qty, last), held
    return (avg_cost if avg_cost > 0 else last), held


def limit_offset(conviction: float) -> float:
    """Cierpliwe osobowości (wartość, kwant) stawiają zlecenie z limitem tuż przy kursie: im mniejsze przekonanie,
    tym dalej od kursu (0,15–0,40%)."""
    c = max(0.0, min(1.0, conviction))
    return 0.0015 + 0.0025 * (1.0 - c)


PATIENT = (0, 3)
