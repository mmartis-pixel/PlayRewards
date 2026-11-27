---
type: spec
date: 2026-11-16
updated: 2026-11-16
project: Minecraft Commissions
plugin: c) Playtime rewards
status: návrh po review, nestavět před vydáním b)
---

# Spec c) Playtime + daily rewards plugin

Pracovní název: `playrewards` (finální název ověřit na Modrinthu).
Termín v Overview není. Návrh: **do 2027-03-31**. Odhad: **32–38 h** (při 5–10 h/týden 5–7 týdnů). Je to nejtěžší z portfolia kvůli databázi a vláknům.

## Proč tenhle plugin
Ukazuje jedinou věc, kterou a) ani b) neukážou a kterou klienti u dražších zakázek chtějí: **data hráčů v databázi, bezpečně a bez lagů**. PlayTimeManager a podobné mají víc funkcí; tady jde o to předvést:
- SQLite i MySQL za jedním rozhraním
- všechny dotazy mimo hlavní vlákno
- žádná ztráta dat při pádu nebo restartu
- GUI na výběr odměny + PlaceholderAPI

Storage vrstva (moduly 2, 3, 8) je kód, který se pak kopíruje do každé zakázky s daty hráčů.

## Scope V1

**Počítání času**
- Vlastní počitadlo aktivního času (ne vanilla statistika), aby šlo vynechat AFK a sdílet čas přes MySQL.
- AFK: hráč je neaktivní, když se `afk-timeout` (default 5 min) nepohnul, neotočil, nepsal do chatu a nepoužil příkaz. Neaktivní čas se nepočítá (config: `count-afk: false`).
- Pohyb se zjišťuje vzorkováním každých 5 s (porovnání pozice a rotace), ne přes `PlayerMoveEvent`.
- Přičítá se skutečně uplynulý čas podle hodin, nejvýš 10 s na vzorek (po lagu nebo zmrazení ticků nenaskočí minuty naráz).

**Odměny za odehraný čas (milníky)**
- V configu seznam: `id`, `after` (např. `10h`), `commands`.
- Splněné milníky se ukládají podle `id`, ne podle času. Když admin změní `after`, nikdo nedostane odměnu dvakrát.
- Milník se vyhodnocuje za běhu, odměna hned + zpráva.

**Denní odměna**
- `/daily` otevře GUI se 7 dny série. Dnešní den jde vybrat kliknutím.
- Jednou za kalendářní den v časové zóně z configu. Pravidlo série: poslední výběr včera → série +1 (po 7 zpět na 1); poslední výběr dnes → už vybráno; jinak → 1.
- Odměny = konzolové příkazy s `%player%` pro každý den.

**Úložiště**
- `storage.type: sqlite | mysql`. SQLite default (soubor ve složce pluginu), MySQL s connection poolem.
- Tabulky: `players` (uuid, name, playtime_seconds, streak, last_daily_date, last_seen), `claimed_milestones` (uuid, milestone_id, claimed_at; primární klíč uuid + milestone_id), `schema_version`.
- Migrace schématu podle `schema_version` (i kdyby V1 měla jen verzi 1, mechanismus musí existovat).

**Příkazy a permissions**
| Příkaz | Permission |
|---|---|
| `/playtime` | `playrewards.playtime` (default true) |
| `/playtime <hráč>` | `playrewards.playtime.others` |
| `/playtime top` | `playrewards.top` (default true) |
| `/daily` | `playrewards.daily` (default true) |
| `/playrewards set/reset <hráč> ...`, `reload` | `playrewards.admin` |

**PlaceholderAPI** (soft-depend)
- `%playrewards_playtime%`, `%playrewards_hours%`, `%playrewards_streak%`, `%playrewards_daily_available%`, `%playrewards_next_milestone%`
- `%playrewards_top_<n>_name%`, `%playrewards_top_<n>_time%` (n = 1–10)
- Žebříček je cache obnovovaná asynchronně každých pár minut. Placeholder nikdy nesahá do databáze ani na Bukkit API.

**Config**
- `config.yml` (storage, afk, milníky, denní odměny, časová zóna, intervaly ukládání) s komentářem u každého klíče.
- `messages.yml` v MiniMessage, názvy a lore položek v GUI taky konfigurovatelné.

## Mimo scope
Opakované milníky (`repeat-every`), admin `add`/`remove`, klikání jako známka aktivity, import z jiných pluginů, PostgreSQL/MariaDB ovladač, web, Folia, AFK kick, rank-up přes LuckPerms API (jde udělat příkazem v odměně), editor odměn ve hře, migrace mezi SQLite a MySQL.

**Víc serverů na jedné MySQL:** návrh s tím počítá (přírůstky, atomické výběry), ale V1 to **neslibuje**. V README uvést jako „experimental, not tested on a live network“. Na mém stroji nejdou pustit dva servery naráz.

## Hrany, které musí být otestované
1. Pád serveru: ztratí se maximálně čas od posledního flush (`save-interval`, default 5 min).
2. Normální vypnutí: v `onDisable` se uloží všichni hráči v cache synchronně, nic nezůstane ve frontě.
3. Hráč se odpojí a hned připojí: nesmí načíst starou hodnotu.
4. Dvojklik na denní odměnu / dvě GUI naráz: odměna jen jednou.
5. Zápis času jako přírůstek (`playtime = playtime + ?`): dvě instance úložiště nad jednou databází si data nepřepíšou (test na úrovni Storage).
6. Databáze nedostupná při startu (plugin se vypne se srozumitelnou hláškou) a výpadek MySQL za běhu (data zůstanou v paměti, zápis se zopakuje).
7. Půlnoc a změna letního/zimního času u denní odměny; hráč online přes půlnoc.
8. Změna configu milníků po tom, co je hráči splnili; smazaný milník.
9. `/playtime <hráč>` pro offline hráče, pro hráče, který na serveru nikdy nebyl, a pro jméno, které měli postupně dva hráči (vybere se naposledy viděný).
10. Změna jména hráče (klíč je UUID, jméno a `last_seen` se při připojení aktualizují).
11. Admin `set`/`reset` pro online hráče (cache i DB zůstanou v souladu).
12. Chybí PlaceholderAPI → bez stack trace.
13. Načtení dat při připojení selže nebo trvá dlouho: hráč se **připojí**, čas se mu nepočítá a neukládá, dokud se data nenačtou. Nesmí se mu přepsat záznam nulou.
14. Hráč se odpojí mezi kliknutím na denní odměnu a potvrzením z databáze.

## Technická rozhodnutí
(Ověření tvrzení: [[Research - Paper 26.3 API]].)
- Paper 26.3, Java 25, šablona z `guishop`, `plugin.yml`, Brigadier příkazy (stejně jako b).
- Rozhraní `Storage` s implementacemi `SqliteStorage` a `MysqlStorage`. Zbytek pluginu o typu databáze neví. Společný JDBC kód, rozdíly v SQL (upsert `ON CONFLICT … DO UPDATE` vs `ON DUPLICATE KEY UPDATE`, `INSERT OR IGNORE` vs `INSERT IGNORE`) ve dvou malých třídách dialektu.
- **Jedno vlákno pro všechny dotazy** u obou databází (jednovláknový executor), výsledky přes `CompletableFuture`. Zaručuje pořadí: uložení při odpojení proběhne před načtením při novém připojení (hrana 3). Zpět na hlavní vlákno jen přes scheduler.
- Načtení dat v `AsyncPlayerPreLoginEvent` (běží mimo hlavní vlákno). Selhání nezakazuje přihlášení, jen označí hráče jako „nenačtený“ (hrana 13). `PlayerLoginEvent` je v 26.3 deprecated, nepoužívat.
- Uložení při quit, periodický flush, synchronní flush v `onDisable` (executor `shutdown` + `awaitTermination` s limitem 10 s, pak zavřít pool). Nespoléhat na to, že před `onDisable` přijdou quit eventy.
- V paměti se drží „neuložený přírůstek“ na hráče, do DB jde přírůstek.
- **Výběry jsou atomické v SQL, ne v paměti.** Denní odměna: `UPDATE players SET last_daily_date = ?, streak = ? WHERE uuid = ? AND (last_daily_date IS NULL OR last_daily_date < ?)`, odměna jen když se změnil 1 řádek. Milník: vložení do `claimed_milestones`, odměna jen když se řádek vložil. Řeší dvojklik i dva servery.
- Po kliknutí v GUI se hráč označí „výběr probíhá“, další kliky se ignorují. Odměnové příkazy běží na hlavním vlákně po potvrzení z DB, i když se hráč mezitím odpojil (hrana 14, zalogovat).
- UUID jako `CHAR(36)`, datum jako text `YYYY-MM-DD`. Dnešek = `LocalDate.now(clock)` v zóně z configu.
- **HikariCP (vyřešeno):** `libraries: [com.zaxxer:HikariCP:7.1.0]` v `plugin.yml`, v Gradlu `compileOnly`. JDBC ovladače se nepřibalují, Paper 26.3 má `sqlite-jdbc 3.49.1.0` a `mysql-connector-j 9.2.0`. Server si HikariCP stáhne z Maven Central při prvním startu. Záloha pro server bez internetu: shade + relocate (`com.gradleup.shadow` 9.6.1). SQLite jde přes jedno obyčejné spojení bez poolu.
- Testy: `testImplementation("org.xerial:sqlite-jdbc:3.49.1.0")` (stejná verze jako server), SQLite v paměti. Sada testů kontraktu `Storage` je abstraktní třída: SQLite ji spouští vždy, MySQL jen když je nastavená adresa testovací databáze.
- `/playtime <hráč>` hledá jméno ve vlastní tabulce (bez ohledu na velikost písmen, nejnovější `last_seen`), ne přes `Bukkit.getOfflinePlayer(String)`.
- Logika série (`DailyStreak`), milníků a AFK je čistá Java s `Clock`, testovaná bez serveru.
- GUI přes vlastní `InventoryHolder` (stejný vzor jako v pluginu a).

## Paper věci, které se tu naučím
- `AsyncPlayerPreLoginEvent` a pravidla, co se smí dělat mimo hlavní vlákno
- JDBC + connection pool, `libraries:` v `plugin.yml`
- `CompletableFuture` + návrat na hlavní vlákno přes scheduler
- Hledání offline hráčů ve vlastních datech
- PAPI expanze s cachovanými daty

## Moduly a prompty pro Claude Code

**Příprava (ručně):** zkopírovat `guishop` → `C:\MinecraftPlugins\playrewards`, přejmenovat balíček, tenhle soubor zkopírovat do repa jako `SPEC.md`.

**Společná hlavička (vložit před každý prompt):**
```
Přečti SPEC.md. Udělej jen modul uvedený níže, nic mimo jeho scope.
Postup: nejdřív testy logiky (JUnit/MockBukkit), pak implementace.
Paper 26.3 API ověřuj v javadocu (jd.papermc.io), nehádej z paměti.
Co MockBukkit neumí nasimulovat, netestuj oklikou: dej to do herního checklistu.
Build na mém stroji trvá asi 5 minut. Spusť ./gradlew build jednou na konci, ne po každé změně.
Paper-specifické věci mi krátce vysvětli, Javu ne.
Na konci: shrnutí změn a checklist, co mám otestovat ve hře.
Necommituj, dokud nepotvrdím test ve hře.
```

| # | Modul | Hodiny | Model / effort | Prompt (za hlavičku) |
|---|---|---|---|---|
| 1 | Kostra, config, messages, reload | 2 | Sonnet, medium | `Modul 1: načítání configu a messages (MiniMessage), /playrewards reload přes Brigadier, permissions. Převezmi řešení z guishop. Parser časů typu "10h", "30m" s testy.` |
| 2 | Storage: SQLite | 5 | **Opus, high** | `Modul 2: rozhraní Storage, SqliteStorage, třída dialektu, schéma a migrace podle schema_version, jednovláknový executor, CompletableFuture API. Abstraktní sada testů kontraktu Storage, SQLite ji spouští v paměti. Zápis času jako přírůstek, atomický výběr denní odměny a milníku podle SPEC.md. Hrana 5. Žádné volání z hlavního vlákna.` |
| 3 | Životní cyklus dat | 5 | **Opus, high** | `Modul 3: cache hráčů, načtení v AsyncPlayerPreLoginEvent, stav "nenačtený", uložení při quit, periodický flush, synchronní flush v onDisable. Pokryj hrany 1, 2, 3, 10 a 13.` |
| 4 | Počítání času a AFK | 3 | Sonnet, medium | `Modul 4: vzorkování aktivity každých 5 s, AFK logika jako čistá třída s Clock a testy, přičítání uplynulého času do cache (strop 10 s na vzorek). /playtime pro sebe.` |
| 5 | Milníky | 3 | Sonnet, medium | `Modul 5: milníky z configu, výběr přes atomické vložení do claimed_milestones, odměnové příkazy na hlavním vlákně. Hrana 8.` |
| 6 | Denní odměna | 5 | Sonnet, high | `Modul 6: DailyStreak jako čistá logika s Clock (testy na půlnoc, změnu času, vynechaný den, den 7 → 1), GUI přes vlastní InventoryHolder, výběr přes atomický UPDATE a stav "výběr probíhá". Hrany 4, 7 a 14.` |
| 7 | Příkazy, top, PAPI | 4 | Sonnet, medium | `Modul 7: /playtime <hráč> (i offline, asynchronně, hledání ve vlastní tabulce), /playtime top s cachovaným žebříčkem, admin set/reset, PlaceholderExpansion čtoucí jen z cache. Nejdřív ověř ve wiki PlaceholderAPI aktuální vzor expanze. Hrany 9, 11, 12.` |
| 8 | MySQL | 5 | **Opus, high** | `Modul 8: MysqlStorage a jeho dialekt, HikariCP přes libraries v plugin.yml (viz SPEC.md). Nejdřív na testovacím serveru ověř, že se knihovna stáhne a pool naběhne. Spusť sadu testů kontraktu Storage proti lokální MySQL. Opakování zápisu při výpadku. Hrana 6.` |
| 9 | Review a vydání | 4 | **Opus, high** | `Modul 9: nic neopravuj. Projdi kód proti SPEC.md se zaměřením na vlákna a ztrátu dat, vypiš nálezy podle závažnosti. Po schválení oprav, pak README a text Modrinth stránky.` |

## Hotovo, když
- [ ] Všech 14 hran otestováno (SQLite ve hře, MySQL přes sadu testů kontraktu + jednou ve hře)
- [ ] Žádný dotaz na hlavním vlákně (ověřit přes `/spark profiler` nebo log varování)
- [ ] README + komentovaný config + GIF z `/daily` GUI, víc serverů označeno jako experimental
- [ ] Vydáno na GitHubu a Modrinthu

## Změny po review
Oponentní průchod + ověření faktů, 2026-11-16. Původní verze je v `~ARCHIVE~/2026-11-16 pred velkou revizi/`.
- **Vyřešena otevřená otázka:** HikariCP přes `libraries:` v `plugin.yml`, ovladače SQLite i MySQL jsou v Paperu 26.3 přibalené. Ověřování přesunuto z modulu 8 do rozhodnutí (zůstává jen kontrola na běžícím serveru).
- **Díra v návrhu, opraveno:** dvojklik a dva servery se řešily „v paměti“, což mezi servery nefunguje. Výběr denní odměny a milníku je teď atomický v SQL.
- **Díra, opraveno:** nebylo řečeno, co se stane, když načtení při připojení selže. Nová hrana 13: hráč se připojí, ale nic se mu nepočítá ani nepřepisuje.
- **Zjednodušeno:** jedno vlákno pro dotazy i u MySQL místo „pool vláken“. Dává pořadí operací zadarmo a řeší hranu 3.
- **Vyškrtnuto:** `repeat-every`, admin `add`/`remove`, klikání jako aktivita. Slib „funguje na síti serverů“ změněn na experimental, protože ho na mém stroji nejde otestovat. Hrana 5 je teď test na úrovni Storage.
- **Opraveno podle researche:** `PlayerLoginEvent` je deprecated. Testy proti stejné verzi sqlite-jdbc, jakou má server. Testcontainers vyřazeny (Docker na Celeronu se 7,8 GB RAM), místo toho lokální MySQL a volitelný běh sady testů.
- **Doplněno:** sloupec `last_seen` (dvě stejná jména), strop přičítaného času na vzorek, hrana 14.
- **Odhad:** 25–30 h → 32–38 h, přidány hodiny po modulech a návrh termínu 2027-03-31. Sada testů kontraktu vzniká už v modulu 2, aby MySQL v modulu 8 nepřineslo překvapení.
- **Neověřeno:** `libraries:` s HikariCP na běžícím serveru, kompatibilita přibaleného Connector/J s MariaDB serverem (proto testovat proti MySQL).
