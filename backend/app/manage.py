"""Polecenia administracyjne uruchamiane na komputerze z serwerem (bez aplikacji).

  python -m app.manage role <nazwa> owner|admin|developer|player   – nadaje rolę
  python -m app.manage password <nazwa>                             – ustawia hasło (pyta bez echa)
  python -m app.manage list                                         – lista graczy i ról
"""
import sys

from .db import init_db, transaction, connect
from . import social


def main(argv: list[str]) -> int:
    init_db()
    if len(argv) >= 3 and argv[0] == "role":
        name, role = argv[1], argv[2]
        if role not in social.ROLES:
            print("Rola: " + ", ".join(social.ROLES)); return 2
        with transaction() as db:
            if db.execute("UPDATE accounts SET role=? WHERE lower(username)=lower(?)", (role, name)).rowcount == 0:
                print(f"Nie ma gracza {name}"); return 1
            if role == "owner":
                db.execute("DELETE FROM server_settings WHERE key='owner_setup_code'")
        print(f"{name}: {role}"); return 0
    if len(argv) >= 2 and argv[0] == "password":
        # Hasło wpisywane bez echa – nie trafia do historii PowerShella ani na ekran.
        import getpass
        pw = getpass.getpass("Nowe hasło: ")
        if pw != getpass.getpass("Powtórz hasło: "):
            print("Hasła się różnią"); return 1
        social.check_strength(pw)
        import secrets as _s
        with transaction() as db:
            if db.execute("UPDATE accounts SET password_hash=?, api_key=?, must_change_password=0 WHERE lower(username)=lower(?)",
                          (social.make_password(pw), _s.token_urlsafe(32), argv[1])).rowcount == 0:
                print(f"Nie ma gracza {argv[1]}"); return 1
        print("Hasło zmienione, stare logowania unieważnione"); return 0
    if argv[:1] == ["list"]:
        with connect() as db:
            for r in db.execute("SELECT id,username,role,banned,api_key FROM accounts ORDER BY id"):
                if not social.is_system_key(r["api_key"]):
                    print(f"{r['id']:>5}  {r['username']:<24} {r['role']:<10} {'ZABLOKOWANY' if r['banned'] else ''}")
        return 0
    print(__doc__); return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
