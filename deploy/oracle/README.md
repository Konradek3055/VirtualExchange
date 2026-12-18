# VirtualExchange na Oracle Cloud (wersja serwerowa)

Ten sam serwer gry co w wersji lokalnej (`tools/serwer/start_server.ps1`), przygotowany do pracy w internecie przez całą dobę:

- **HTTPS:** Caddy sam zdobywa i odnawia darmowy certyfikat Let's Encrypt, więc hasła i klucze nie idą jawnym tekstem.
- **Usługa systemowa:** uruchamia się po restarcie maszyny i podnosi się po awarii.
- **Tryb produkcyjny** (`VE_ENV=production`):
  - bez publicznej mapy API (`/docs`), bez CORS i bez konta demo,
  - limity zapytań i prób logowania liczone dla prawdziwego adresu każdego gracza,
  - nagłówki bezpieczeństwa.
- **Utwardzona usługa:** osobny użytkownik, system plików tylko do odczytu, zapis wyłącznie do katalogu z bazą.
- **Codzienna kopia bazy** (14 ostatnich), automatyczne łatki bezpieczeństwa systemu, fail2ban dla SSH.

Kod gry jest wspólny dla obu wersji. Każda poprawka w repozytorium trafia na Oracle jednym poleceniem `update.sh`.

## Jaka maszyna

W Oracle Cloud Free Tier wybierz **VM.Standard.A1.Flex** (Ampere, ARM) z obrazem **Canonical Ubuntu 24.04**:
- Wystarczy **1 OCPU i 6 GB RAM**.
- Od 15 czerwca 2026 darmowy limit ARM to łącznie 2 OCPU i 12 GB RAM (wcześniej 4 i 24). Nie przekraczaj go, bo Oracle wyłącza maszyny ponad limit.
- Na małej maszynie AMD (1 GB RAM) też zadziała: instalator doda wtedy plik wymiany.

## Krok po kroku

### 1. Utwórz maszynę
1. Oracle Console → Compute → Instances → **Create instance**.
2. Image: *Canonical Ubuntu 24.04*. Shape: *Ampere → VM.Standard.A1.Flex*, 1 OCPU, 6 GB.
3. Dodaj swój klucz SSH (albo pobierz wygenerowany) i utwórz maszynę. Zapisz jej **publiczny adres IP**.

### 2. Otwórz porty w Oracle (Security List)
Networking → Virtual Cloud Networks → Twoja sieć → Security Lists → Default → **Add Ingress Rules**:

| Źródło | Protokół | Port | Po co |
|---|---|---|---|
| `0.0.0.0/0` | TCP | 80 | certyfikat HTTPS i przekierowanie |
| `0.0.0.0/0` | TCP | 443 | gra (HTTPS) |

Portu 8000 **nie** otwieraj: serwer gry słucha tylko lokalnie, a z internetu wchodzi się przez Caddy. SSH (22) najlepiej ogranicz do swojego IP.

Obraz Ubuntu od Oracle ma też własną zaporę (iptables); instalator otwiera w niej porty 80 i 443.

### 3. Zainstaluj
```bash
ssh ubuntu@<IP_SERWERA>
git clone -b beta https://github.com/Konradek3055/VirtualExchange.git
cd VirtualExchange/deploy/oracle
sudo ./install.sh
```

Bez własnej domeny serwer dostanie adres **`<IP-z-myślnikami>.sslip.io`**, np. `130-61-10-20.sslip.io`. To darmowa nazwa wskazująca na Twoje IP, z prawdziwym certyfikatem HTTPS.

Masz domenę albo darmową nazwę z DuckDNS? Ustaw rekord A na IP serwera i podaj ją przy instalacji:
```bash
sudo ./install.sh gra.mojadomena.pl ja@example.com
```
Ponowne uruchomienie `install.sh` bez argumentów zachowuje wcześniej ustawiony adres.

Repozytorium prywatne? Sklonuj je z tokenem GitHub (`https://<token>@github.com/...`) albo dodaj na serwerze klucz wdrożeniowy (deploy key) tylko do odczytu.

### 4. Połącz aplikację i zostań właścicielem
1. W aplikacji: Ustawienia → **Online · serwer** → adres `https://<adres-z-instalatora>/`.
2. Załóż konto.
3. Na serwerze nadaj sobie rolę właściciela: `sudo ve-manage role <twoja_nazwa> owner`.

Panel administratora w przeglądarce: `https://<adres>/admin/panel`.

## Przeniesienie gry z Windowsa

Baza z komputera to plik `backend\virtualexchange.sqlite3`. Zamknij serwer na Windowsie, skopiuj plik na Oracle i wgraj go:
```powershell
scp backend\virtualexchange.sqlite3 ubuntu@<IP_SERWERA>:~/
```
```bash
sudo ~/VirtualExchange/deploy/oracle/restore.sh ~/virtualexchange.sqlite3
```
Konta, salda, firmy i kopalnie przechodzą w całości. Obecna baza na serwerze trafia najpierw do kopii zapasowych.

## Codzienna obsługa

| Co | Polecenie |
|---|---|
| Aktualizacja do najnowszego kodu | `sudo ~/VirtualExchange/deploy/oracle/update.sh` |
| Logi na żywo | `journalctl -u virtualexchange -f` |
| Stan usługi | `systemctl status virtualexchange` |
| Restart | `sudo systemctl restart virtualexchange` |
| Role, hasła, lista kont | `sudo ve-manage role <nazwa> admin`, `sudo ve-manage password <nazwa>`, `sudo ve-manage list` |
| Ręczna kopia bazy | `sudo systemctl start virtualexchange-backup` |
| Powrót do kopii | `sudo ~/VirtualExchange/deploy/oracle/restore.sh /var/backups/virtualexchange/<plik>` |
| Ustawienia serwera | `sudo nano /etc/virtualexchange.env`, potem restart |

Aktualizacja najpierw robi kopię bazy, a po restarcie sprawdza, czy serwer odpowiada. Jeśli nie odpowiada, pokazuje log.

## Gdzie co jest

| Ścieżka | Zawartość |
|---|---|
| `/opt/virtualexchange/backend` | kod serwera (tylko do odczytu dla usługi) |
| `/opt/virtualexchange/venv` | środowisko Pythona |
| `/var/lib/virtualexchange/virtualexchange.sqlite3` | baza gry |
| `/var/backups/virtualexchange/` | kopie bazy |
| `/etc/virtualexchange.env` | ustawienia (opis w `virtualexchange.env.example`) |
| `/etc/caddy/Caddyfile` | HTTPS i przekazywanie ruchu do gry |

## Bezpieczeństwo w skrócie

- Z internetu dostępne są tylko porty 80 i 443 (Caddy). Serwer gry nasłuchuje na `127.0.0.1:8000`.
- Limity zapytań i prób logowania są zawsze włączone i liczone na adres gracza; Caddy przekazuje go w nagłówku, któremu serwer ufa tylko od `127.0.0.1`.
- Usługa działa jako użytkownik `virtualexchange` bez uprawnień. Kod jest tylko do odczytu, a zapisywać może wyłącznie katalog bazy.
- Baza i kopie mają uprawnienia `600`, bo zawierają skróty haseł i klucze API. Caddy celowo nie prowadzi dziennika dostępu, bo zapisałby w nim klucze API z nagłówków.
- WebSockety mają osobne limity: najwyżej 20 połączeń z jednego adresu, 2000 łącznie i ramki do 64 KB.
- Role i reset haseł nadaje tylko właściciel, a z konsoli serwera robi się to przez `ve-manage`.
- System sam instaluje łatki bezpieczeństwa (`unattended-upgrades`), a fail2ban blokuje zgadywanie haseł SSH.

## Uwagi

- Oracle może zatrzymać darmową maszynę, która przez dłuższy czas prawie nic nie robi. Serwer z botami rynku stale pracuje, więc to mało prawdopodobne, ale warto mieć kopie bazy również u siebie:
  ```bash
  scp ubuntu@<IP_SERWERA>:/var/backups/virtualexchange/<plik> .
  ```
  Kopie należą do użytkownika usługi i mają prawa `600`. Przed pobraniem skopiuj więc plik do swojego katalogu przez `sudo cp` i ustaw siebie jako właściciela przez `sudo chown ubuntu`.
- Serwer działa jako jeden proces (zlecenia, WebSockety i pętle gry są w pamięci), więc nie zwiększaj liczby workerów uvicorna.
