# MuseRooms HA

**English** · [繁體中文](#繁體中文)

MuseRooms HA is a fork of [muserooms/android](https://github.com/muserooms/android) that adds a local
Home Assistant control panel and a live status strip to the MuseRooms standby screen.

It is an independent project and is not affiliated with or endorsed by the upstream authors.
Licensed under the MIT License (see [LICENSE](LICENSE)); the upstream copyright notices are kept.

![MuseRooms HA English dark dashboard](docs/images/readme/dashboard-en-dark.png)

*Screenshot automatically generated from synthetic demo data.*

## What this fork adds

- **Home Assistant control panel**: a "Home control" pill in the lower-right corner of the standby
  screen opens a full-screen panel of buttons. The panel closes by itself after 60 seconds idle, or
  with Back / "Back to standby".
- **Multi-domain entities**: buttons can call
  - `script.*` and `scene.*` → `turn_on`
  - `switch.*`, `light.*`, `input_boolean.*`, `fan.*` → `toggle` by default, or `turn_on` / `turn_off`
  - `cover.*` → `toggle` by default, or `open` / `close`
  - `media_player.*` → `media_play_pause` by default, or `turn_on` / `turn_off`
  - `lock.*` → `unlock` when currently `locked`, otherwise `lock` (or explicit `lock` / `unlock`); asks for confirmation by default
  - `vacuum.*` → `return_to_base` when currently `cleaning`, otherwise `start` (or explicit `start`, `return_to_base` / `dock`, `pause`, `stop`)
  - `climate.*` → `turn_on` when currently `off`, otherwise `turn_off` (or explicit `turn_on` / `turn_off`)

  Buttons whose entity is `on`, `open`, `opening`, `playing`, `unlocked`, `cleaning`, or an active
  climate mode (`heat`, `cool`, `heat_cool`, `auto`, `dry`, `fan_only`) are highlighted, refreshed
  when the panel opens and after each press. Long-pressing any button shows its details (name, entity
  ID, current state, `state_entity` if set, and relative last-changed time), with **Refresh** to
  re-fetch that entity immediately and **Copy id** to copy its entity ID(s) to the clipboard.
- **Live status strip**: appliance states and temperature / humidity sensors next to the pill and in
  the panel. Raw states can be renamed (`state_labels`), idle appliances can be hidden, and
  temperature + humidity sensors of the same room are merged into one chip such as
  `Living room 24.5°C 58%`. Sensors whose name contains words like `battery` or `cpu` are skipped.
- **JSON dashboard config**: buttons, appliances and status rules live in
  `files/ha/dashboard.json` inside the app's private storage, so changing them needs no rebuild.
  If the file is missing or invalid, the panel simply shows no buttons.
- **Voice feedback**: an optional spoken confirmation after each press, using the system language.
- **Settings**: a guided **Setup wizard** (URL → token → connection test → button picker →
  health-check checklist, also offered automatically on first panel open when setup is incomplete),
  HA URL, long-lived access token (masked), a **Test** button that checks the connection and shows
  the entity count, voice feedback on/off, and a dashboard reload.
- **Day/night standby rooms**: the standby background is the MuseRooms scene. A day scene and a
  night scene can be set through the upstream scene feature (`display.set_scene`, see
  [docs/rooms.md](docs/rooms.md)); the night version is shown at night.

The app ID is `io.github.arthur0858.museroomsha`, so it installs alongside upstream
`io.github.muserooms`.

## Quick start

1. **Install the APK** on an Android 11+ device (tested upstream on an Echo Show 5 with LineageOS):

   ```sh
   adb install muserooms-ha-public-debug.apk
   ```

   Upstream setup (pairing with Muse, kiosk mode) is described in [docs/install.md](docs/install.md).
   The HA panel works without pairing.

2. **Create a Long-Lived Access Token** in Home Assistant: open your profile → *Security* →
   *Long-lived access tokens* → *Create token*. Copy it once; it is not shown again.

3. **Configure HA in the app**: open Settings → *Home Assistant* and set
   - *HA URL* (default `http://homeassistant.local:8123`; a LAN address such as
     `http://192.168.1.10:8123` also works),
   - *HA long-lived access token*,
   - then tap *Test* on *HA connection test*.

   Or from a computer (the token is not echoed back):

   ```sh
   adb shell am broadcast -a io.github.muserooms.ACTION_SET_HA_CONFIG \
     -n io.github.arthur0858.museroomsha/io.github.muserooms.service.AdminCommandReceiver \
     --es url http://homeassistant.local:8123 --es token YOUR_TOKEN --ez tts true
   ```

4. **Push `dashboard.json`**. Start from [examples/dashboard.example.json](examples/dashboard.example.json)
   and edit the labels and entity IDs:

   ```sh
   adb push examples/dashboard.example.json /data/local/tmp/dashboard.json
   adb shell "cat /data/local/tmp/dashboard.json | run-as io.github.arthur0858.museroomsha sh -c 'mkdir -p files/ha && cat > files/ha/dashboard.json'"
   adb shell am broadcast -a io.github.muserooms.ACTION_RELOAD_HA_DASHBOARD \
     -n io.github.arthur0858.museroomsha/io.github.muserooms.service.AdminCommandReceiver
   ```

   The running screen reloads the file at once. It is also re-read on resume and when the panel
   opens if the file changed, and Settings → *HA dashboard config* → *Reload* does the same.
   (`run-as` works with debug builds.)

5. **Optional day/night room backgrounds**: set a day scene and a night scene with the upstream
   scene feature described in [docs/rooms.md](docs/rooms.md).

### Auto-discover HA (mDNS) & guided setup wizard

In the Setup wizard URL step (and Settings → *Home Assistant* → *HA URL*), tap **Find Home Assistant**
to scan the local network via mDNS (`_home-assistant._tcp`) and list discovered instances with their
name, URL, and version. Tap any result to fill the URL. If nothing is found, the dialog suggests
common fallback addresses (`http://homeassistant.local:8123` and your Wi-Fi gateway on port `8123`)
and reminds you to check that both devices are on the same Wi-Fi.

During the wizard's connection test step, after REST API verification succeeds, the app also probes
WebSocket (`/api/websocket`) for up to 5 seconds: if supported, it confirms realtime push is ready;
if blocked (common with some reverse proxies), it automatically switches `realtime` to `"off"` in
`dashboard.json` (preserving all other fields) so the panel uses REST polling. The final checklist
step also includes an **Open dashboard editor** button.

### Dashboard editor

Settings → *Home Assistant* → *Dashboard editor* opens an in-app visual editor for `dashboard.json`,
so you can manage buttons, appliances, and rooms without editing JSON by hand or using ADB:

- **Buttons**: add from all supported Home Assistant domains (`light`, `switch`, `cover`, `fan`,
  `climate`, `vacuum`, `input_boolean`, `media_player`, `lock`, `scene`, `script`), reorder with
  `↑` / `↓`, edit label, spoken feedback (`spoken` / `spoken_off`), action, and `state_entity`, or
  remove.
- **Appliances**: add from detected `sensor.*` status entities (or enter manually), reorder, rename,
  and toggle `hide_when_idle`.
- **Rooms**: reorder climate rooms (`room_order`) and set or clear display aliases (`room_aliases`).
- **Live preview & safety**: the top preview updates after every change with each button's current
  state, supports up to 20 steps of Undo, validates before saving, confirms before discarding
  unsaved edits, and preserves any unknown custom fields in `dashboard.json`. If HA cannot be
  reached, the editor still opens in offline editing mode.

### In-app button picker

Settings → *Home Assistant* → *HA dashboard config* → *Pick from HA* loads the entities from your
Home Assistant and shows a checklist of controllable ones (light, switch, cover, fan, climate, vacuum,
input_boolean, media_player, lock, scene, script), sorted by type and name. Buttons already in dashboard.json
are pre-checked. On *Save*, unchecked buttons are removed, kept buttons keep their custom label,
action and spoken texts, and newly checked entities are added with their friendly name. The file is
written to files/ha/dashboard.json and the screen reloads it at once. No computer or ADB needed.

### Appliance finish announcements, notifications, reminders, and quiet hours

When a configured appliance goes from an active state (for example running, washing, drying,
paused) to a finished state (`announce_states`, default `finished`, `complete`, `done`), the
device speaks "[label] [state]", for example "Washer Finished". It announces once per cycle, never
on app start, and stays silent during `quiet_hours` (for example `"23:00-06:00"`, which may cross
midnight) or when voice feedback is off.

When `appliance_notify` is enabled (default `false` for lock-screen privacy), finishing an appliance
also posts a local Android notification even when voice feedback is off or during `quiet_hours`
(quiet hours use the silent `ha_appliance_quiet` channel; normal hours use `ha_appliance`).
Notifications use `VISIBILITY_PRIVATE` with a detail-free lock-screen summary, and include a
**"Taken out"** action button (private-only, never shown on the lock screen) that cancels only that
appliance's current completion cycle reminder and notifications while preserving future cycles. You
can grant notification permission directly from the Dashboard editor's **Appliances** tab.

Setting `appliance_reminder_minutes` (valid `0`–`240`, default `0` = off) triggers a one-time
unemptied reminder if an appliance remains in a finished state for that long (resets once it leaves
the finished state; deferred during `quiet_hours` until quiet hours end). Dishwashers prompt to open
the door to air dry; other appliances prompt to unload.

### Standby clock size, burn-in shift, night mode, and power save

`clock_scale` (0.8 to 1.6, default 1.0) enlarges the standby clock; its box grows with it and the
date moves down so nothing is clipped. With `burn_in_shift` (default `true`), the clock, HA status
strip, and (in `light`, `high_contrast`, `night_amber`, or power-save) panel content shift gently to
reduce burn-in (`light` up to ±8dp, `high_contrast` up to ±6dp without dimming text alpha, `dark` up
to ±4dp; `night_amber` and power-save shift every 2 minutes).

With `night_mode` enabled, during `quiet_hours` the standby HA strip is dimmed (`dim_alpha`, 0.1–1.0,
default `0.35`) or hidden (`hide_ha_strip: true`, leaving only the clock), and screen brightness can
optionally be lowered (`brightness`, 0.01–1.0; omitted keeps system brightness). Opening the HA panel
temporarily restores normal brightness.

With `power_save` enabled (`{ "enabled": true, "idle_minutes": 5, "brightness": 0.15 }`,
`idle_minutes` `1`–`120`, `brightness` `0.02`–`1.0`), the standby screen dims with a dark scrim and
lowered window brightness after idle timeout (halved to at least 1 minute when unplugged below 40%
battery) or during `quiet_hours` when uninteracted. Touches on the underlying standby room screen
also reset the idle timer (throttling move events without consuming touches). The first tap on the
power-save scrim only wakes the screen without triggering controls underneath; brightness priority is
interaction > power save > night mode > system default.

### Connection errors and automatic reconnect

When Home Assistant cannot be reached, the panel says why: the token was rejected (401/403), the
request timed out, the host name could not be found, the connection was refused (check address and
port), the TLS/SSL handshake failed, plain HTTP is blocked for that address, or the address is not a
Home Assistant server. While the failure is temporary, the status is polled again sooner and the
delay doubles after each failure (5 s, 10 s, 20 s, 40 s, up to the normal 60 s), so the screen
recovers quickly once HA is back. While disconnected, the panel shows a live retry countdown
("Reconnecting in Ns") alongside the last successful update time. A rejected token keeps the normal
interval.

### Realtime updates and offline cache

By default (`"realtime": "auto"`), the dashboard connects to Home Assistant's WebSocket API
(`/api/websocket`) for instant state updates and event-driven appliance finish announcements,
showing a `● Live` prefix on the status bar and corner chip. While connected in realtime mode,
REST polling slows down to once every 5 minutes as a fallback snapshot. If your reverse proxy does
not support WebSockets, set `"realtime": "off"` in `dashboard.json` to use 60-second REST polling
only.

With `"offline_cache": true` (default), the last known entity states are saved locally to the app's
private storage (`files/ha/state-cache.json`, throttled to at most once per minute) and never
uploaded. On startup or while Home Assistant is restarting, the standby chip and buttons show the
cached states with a `Cached · <age>` prefix until HA reconnects. Setting `"offline_cache": false`
disables caching and deletes any existing cache file.

### Themes, accessibility text size & languages

The HA panel supports five visual themes (`theme` in `dashboard.json`): `"auto"` (default, follows
Android dark mode), `"dark"`, `"light"`, `"high_contrast"` (pure black background, white text
with ≥ 7:1 contrast, and vivid yellow active state), and `"night_amber"` (pure black background with
low-blue-light warm amber text, contrast ≥ 4.5:1). Setting `night_theme` (`"off"` or any theme)
automatically switches to that theme during `quiet_hours` and restores the normal theme afterward.

For readability, `text_scale` supports `"normal"` (1.0×), `"large"` (1.3×, min button height 64dp),
and `"extra_large"` (1.6×, min button height 80dp, single-column scrollable layout with wrapping
labels and screen-reader `contentDescription`). Theme, text size, and quiet-hours theme can all be
previewed live in the **Dashboard editor**.

The HA panel language can be overridden independently of the rest of the app via `language`:
`"auto"` (default, maps `zh-TW`/`zh-Hant`/`zh-HK` → `zh-TW`, `ja` → `ja`, others → `en`), `"en"`,
`"zh-TW"`, or `"ja"`. All HA panel strings are translated across English, Traditional Chinese, and
Japanese.

### Climate target temperature

Long-pressing any `climate.*` button opens its details dialog with the current target temperature
(read from `attributes.temperature` and `attributes.target_temp_step`) plus **－** and **＋**
buttons. Tapping them calls `climate.set_temperature` rounded to the entity's step (clamped to
7–35°C) and refreshes the entity state immediately.

### Trends & daily summary

With `"trends": true` (default), the app keeps a 24-hour rolling history (5-minute buckets) of
temperature and humidity sensors locally in app-private storage (`files/ha/climate-history.json`,
saved at most once every 10 minutes and never uploaded). After connecting to Home Assistant, if any
displayed climate sensor has a gap of 30 minutes or more in its local history, the app calls Home
Assistant's `/api/history/period/...` API (at most once per hour per entity) only to backfill the
missing gap. The panel shows each room's current reading, trend arrow (`↑`/`→`/`↓`), Unicode
sparkline, and a mini line chart (temperature + optional humidity); the standby corner chip adds
only the trend arrow to stay compact. Setting `"trends": false` hides the trend rows and disables
history API calls.

With `daily_summary` enabled (`{ "enabled": true, "time": "21:30", "speak": false }`), the panel
shows a dismissible **Today's summary** card once the configured time is reached, listing each
room's daily temperature/humidity range and today's completed appliances (stored locally for the
current day in `files/ha/appliance-log.json`). When `speak: true` and outside `quiet_hours`, the
first three lines are spoken via TTS. You can also tap the **Summary** button in the panel top bar
at any time, and configure both trends and daily summary in the Dashboard editor's **Rooms** tab.

### Optional charging protection (battery guard)

dashboard.json may contain a battery_guard object: enabled (default false), battery_entity (a
sensor with the battery percentage of the device showing this screen), plug_entity (the switch.*
smart plug powering its charger), low (default 35), high (default 80), and announce (default false).
When enabled, the plug is turned on while the battery is below low and turned off while it is above
high; between the two nothing changes. Missing or unavailable states never switch the plug. When
enabled and configured, the status strip also shows the live battery percentage and plug state (e.g.
`Bat 62% · Plug ON`). Setting `announce: true` speaks a short notice when the plug switches
(respecting `quiet_hours`).

### Import / export dashboard.json (no ADB required)

In **Settings → Home Assistant → Dashboard**, tap **Export config** to save `dashboard.json` through
Android's system file picker (SAF), or **Import config** to load one from storage. Exported files
never contain your Home Assistant access token (any token/secret-like keys are stripped). Imported
files are validated for JSON syntax, size, and dashboard schema before replacing the active config,
with clear error messages if something is wrong.

### Updates

This edition does not check the upstream muserooms/android releases, so it never offers an
upstream APK that would replace it. Install new versions of this edition from its own releases.

### About & what's new

Long-press the status bar (or open **Dashboard health** from the Dashboard editor) and tap
**About & what's new** to view the installed version name, version code, debug-signing notice (when
built as debug), and localized release highlights (English, Traditional Chinese, Japanese). After
upgrading to a new version, opening the HA panel shows a one-time summary of what's new; fresh
installs are not interrupted, and no network requests are made.

### dashboard.json fields

| Field | Meaning |
| --- | --- |
| `buttons` | `{ "label", "entity_id", "action"?, "spoken"?, "spoken_off"?, "state_entity"?, "confirm"? }`. `action`: `auto` (default), `turn_on`, `turn_off`, `toggle`, `open`, `close`, `lock`, `unlock`, `start`, `return_to_base`, `dock`, `pause`, `stop`. `spoken_off` is said when a toggle ends up off/closed/locked/docked. `state_entity` is an optional HA entity ID used to highlight the button when active (e.g. a TV or plug for a `script.*`/`scene.*` button). `confirm` is an optional boolean asking for confirmation before running (defaults to `true` for `lock.*`, `false` for other domains). Long-press any button to inspect its state and last-changed time. |
| `appliances` | `{ "entity_id", "label", "hide_when_idle"? }` status sensors for the strip. |
| `state_labels` | Raw state (lowercase) → text shown, e.g. `"running": "Running"`. |
| `idle_states` | Raw states treated as idle. Default `power_off`, `off`, `idle`, `standby`, `none`. |
| `all_idle_label` | Shown instead of the appliances when all of them are idle and hidden. Empty = show nothing. |
| `exclude_sensors` | Case-insensitive substrings that keep a sensor out of the climate chips. Default `battery`, `thermal`, `cpu`, `soc`. |
| `group_climate_by_room` | Merge temperature and humidity with the same room name. Default `true`. |
| `max_climate_rooms` | Maximum climate chips. Default `6`. |
| `room_order` | Optional list of room names (case-insensitive) shown first in this order; remaining rooms follow in their original order. |
| `room_aliases` | Optional object mapping a raw room name (case-insensitive) or sensor entity ID to a display room name. |
| `climate_sensors` | Optional whitelist of climate sensor entity IDs. When non-empty, only these sensors are shown, and `unavailable` / `unknown` ones display `offline` instead of being hidden. Empty keeps auto-detection. |
| clock_scale | Standby clock size multiplier, 0.8-1.6. Default 1.0. |
| burn_in_shift | Move the clock and HA strip a few pixels each minute. Default true. |
| announce_on_finish | Speak when an appliance finishes. Default true. |
| announce_states | Raw states counted as finished. Default finished, complete, done. |
| quiet_hours | "HH:MM-HH:MM" (may cross midnight) with no finish announcements. Optional. |
| battery_guard | Optional charging protection: { enabled, battery_entity, plug_entity, low, high, announce? }. Default disabled (`announce` defaults to `false`, respects `quiet_hours`). |
| `night_mode` | Optional standby dimming during `quiet_hours`: `{ enabled, dim_alpha?, hide_ha_strip?, brightness? }`. Default disabled (`dim_alpha` 0.35, `hide_ha_strip` `false`, `brightness` omitted = system default). |
| `realtime` | Realtime WebSocket mode: `"auto"` (default) connects to `/api/websocket` and reduces REST polling to a 5-minute fallback; `"off"` uses REST polling only (useful when a reverse proxy does not support WebSockets). |
| `offline_cache` | Persist the last known entity states in app-private storage (`files/ha/state-cache.json`) for instant startup and HA restarts. Never uploaded. Default `true`; setting `false` removes the cache file. |
| `trends` | Show room climate trend arrows (`↑`/`→`/`↓`), sparklines, and mini line charts backed by local 24h history (`files/ha/climate-history.json`) with gap-only `/api/history/period` backfill. Default `true`. |
| `daily_summary` | Optional daily summary card: `{ enabled, time?, speak? }` (default `{ enabled: false, time: "21:30", speak: false }`). Shows daily climate ranges and today's completed appliances; `speak: true` reads the first 3 lines outside `quiet_hours`. |
| `theme` | Panel color theme: `"auto"` (default, follows system dark mode), `"dark"`, `"light"`, `"high_contrast"` (black background, white text ≥ 7:1 contrast, yellow active), or `"night_amber"` (black background, warm amber text ≥ 4.5:1). |
| `language` | HA panel language override (affects only the HA panel): `"auto"` (default), `"en"`, `"zh-TW"`, or `"ja"`. |
| `appliance_notify` | Send local Android notifications when an appliance finishes (uses silent channel during `quiet_hours`, private lock-screen summary). Default `false`. |
| `appliance_reminder_minutes` | Remind once if an appliance stays finished for this many minutes (`0`–`240`, default `0` = disabled). Deferred during `quiet_hours`. |
| `text_scale` | Accessibility text size: `"normal"` (1.0×), `"large"` (1.3×, 64dp buttons), or `"extra_large"` (1.6×, 80dp buttons). Default `"normal"`. |
| `night_theme` | Optional theme override during `quiet_hours`: `"off"` (default) or any supported theme name. |
| `power_save` | Optional standby power save: `{ enabled, idle_minutes?, brightness? }` (default `{ enabled: false, idle_minutes: 5, brightness: 0.15 }`, `idle_minutes` `1`–`120`, `brightness` `0.02`–`1.0`). |
| `watchdog` | Automatic WebSocket and REST refresh recovery watchdog: `{ enabled?, silent_minutes? }` (default `{ enabled: true, silent_minutes: 15 }`, `silent_minutes` `2`–`240`). Doubles silent wait up to 60 min (or `silent_minutes`), respects `auth_invalid` and `realtime: "off"`, and rate-limits rebuilds to 5 per 10 min. Long-press the status bar or open **Dashboard health** in the editor to inspect status and trigger manual reconnect. |
| `memory_guard` | Bounds retained entities and climate history for older devices: `{ enabled?, max_entities?, max_history_entities? }` (default `{ enabled: true, max_entities: 600, max_history_entities: 64 }`, `max_entities` `100`–`5000`, `max_history_entities` `8`–`512`). Always preserves configured buttons, appliances, `climate_sensors`, and `battery_guard`, responds to Android memory pressure, and coalesces high-frequency UI redraws. |
| `widget` | Home screen AppWidget settings: `{ enabled?, privacy?, follow_display? }` (default `{ enabled: true, privacy: true, follow_display: true }`). When `follow_display: true`, the widget follows the active dashboard theme (including `night_theme` during `quiet_hours`) and `text_scale` (reducing lines in large text modes while keeping stale indicators). When `privacy: true`, the widget only shows a generic title and "Tap to open dashboard" and deletes any detailed snapshot (`files/ha/widget-snapshot.json`). Pin from the panel **Widget** button or Dashboard editor without ADB. |
| `lock_screen_shortcuts` | Optional ongoing silent notification (`ha_quick_access`, `IMPORTANCE_LOW`) with quick actions for opening the panel and the first 2 buttons (always asks for confirmation; lock-screen public view hides all button names and home state). Default `false`. Dynamic launcher shortcuts (`ha_*`) are also synced without touching other app shortcuts. |

The HA token is stored only in the app's private preferences and is never written to the dashboard
file or logs.

## Build

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

To regenerate the README screenshots from synthetic demo data:

```sh
./scripts/generate-readme-screenshots.sh
```

---

# 繁體中文

MuseRooms HA 是 [muserooms/android](https://github.com/muserooms/android) 的分支，在 MuseRooms
待機畫面加上本機 Home Assistant 控制面板與即時狀態列。

本專案為獨立分支，與上游作者沒有隸屬或背書關係。採用 MIT 授權（見 [LICENSE](LICENSE)），並保留上游的著作權聲明。

![MuseRooms HA 繁體中文高對比大字看板](docs/images/readme/dashboard-zh-high-contrast.png)

*截圖由示範資料自動產生。*

## 本分支新增功能

- **Home Assistant 控制面板**：待機畫面右下角的「家庭控制」按鈕會開啟全螢幕按鈕面板；閒置 60 秒自動關閉，也可按返回鍵或「返回待機」。
- **多種實體類型**：
  - `script.*`、`scene.*` → `turn_on`
  - `switch.*`、`light.*`、`input_boolean.*`、`fan.*` → 預設 `toggle`，也可指定 `turn_on` / `turn_off`
  - `cover.*` → 預設 `toggle`，也可指定 `open` / `close`
  - `media_player.*` → 預設 `media_play_pause`，也可指定 `turn_on` / `turn_off`
  - `lock.*` → 依目前狀態自動切換 `unlock`（已上鎖時）或 `lock`，也可明確指定 `lock` / `unlock`；預設執行前會跳出確認對話框
  - `vacuum.*` → 依目前狀態自動切換 `return_to_base`（`cleaning` 時）或 `start`，也可明確指定 `start`、`return_to_base`（或 `dock`）、`pause`、`stop`
  - `climate.*` → 依目前狀態自動切換 `turn_on`（`off` 時）或 `turn_off`，也可明確指定 `turn_on` / `turn_off`

  實體狀態為 `on`、`open`、`opening`、`playing`、`unlocked`、`cleaning` 或空調啟用模式（`heat`、`cool`、`heat_cool`、`auto`、`dry`、`fan_only`）的按鈕會以亮色標示；開啟面板與每次按下後都會更新。長按任一按鈕可查看詳細資訊（名稱、實體 ID、目前狀態、若有 `state_entity` 一併顯示，以及最後變更時間），並支援「重新整理」即時單筆重抓狀態與「複製 id」將實體 ID 複製到剪貼簿。
- **即時狀態列**：在按鈕旁與面板上方顯示家電狀態與溫濕度。可用 `state_labels` 把原始狀態換成中文，
  待機中的家電可隱藏，同一房間的溫度與濕度會合併成「客廳 24.5°C 58%」這樣的一格；名稱含
  `battery`、`cpu`、`電池` 等字樣的感測器會略過。
- **JSON 面板設定檔**：按鈕、家電與狀態規則放在 App 私有儲存空間的 `files/ha/dashboard.json`，
  修改後不必重新編譯。檔案不存在或格式錯誤時，面板不會顯示按鈕。
- **語音回饋**：按下成功後可選擇用語音確認，語言跟隨系統。
- **設定頁**：內建免 ADB 的「設定精靈」（依序引導網址 → 權杖 → 連線測試 → 挑選按鈕 → 設定健康檢查，首次開啟未完成設定的面板時也會主動提示）、HA 網址、長期存取權杖（遮蔽顯示）、「測試」連線並顯示實體數量、語音回饋開關、重新載入面板設定。
- **日／夜待機房間**：待機背景就是 MuseRooms 的場景，可用上游場景功能（`display.set_scene`，見
  [docs/rooms.md](docs/rooms.md)）分別設定白天與夜間場景，夜間會顯示夜間版本。

App ID 為 `io.github.arthur0858.museroomsha`，可與上游 `io.github.muserooms` 並存安裝。

## 快速開始

1. **安裝 APK**（Android 11 以上）：

   ```sh
   adb install muserooms-ha-public-debug.apk
   ```

   與 Muse 配對、Kiosk 模式等上游設定請見 [docs/install.md](docs/install.md)；HA 面板不需配對也能使用。

2. **建立長期存取權杖**：在 Home Assistant 開啟個人資料 →「安全性」→「長期存取權杖」→「建立權杖」。
   權杖只會顯示一次，請立即複製。

3. **在 App 內設定 HA**：開啟設定 →「家庭 HA」，填入
   - 「HA 網址」（預設 `http://homeassistant.local:8123`，也可填區網位址如 `http://192.168.1.10:8123`）
   - 「HA 長期存取權杖」
   - 然後在「HA 連線測試」按「測試」。

   也可以從電腦設定（不會回顯權杖）：

   ```sh
   adb shell am broadcast -a io.github.muserooms.ACTION_SET_HA_CONFIG \
     -n io.github.arthur0858.museroomsha/io.github.muserooms.service.AdminCommandReceiver \
     --es url http://homeassistant.local:8123 --es token YOUR_TOKEN --ez tts true
   ```

4. **放入 `dashboard.json`**：以 [examples/dashboard.example.json](examples/dashboard.example.json) 為範本修改標籤與實體 ID：

   ```sh
   adb push examples/dashboard.example.json /data/local/tmp/dashboard.json
   adb shell "cat /data/local/tmp/dashboard.json | run-as io.github.arthur0858.museroomsha sh -c 'mkdir -p files/ha && cat > files/ha/dashboard.json'"
   adb shell am broadcast -a io.github.muserooms.ACTION_RELOAD_HA_DASHBOARD \
     -n io.github.arthur0858.museroomsha/io.github.muserooms.service.AdminCommandReceiver
   ```

   執行中的畫面會立刻重新載入；檔案有變動時，回到前景或開啟面板也會重新讀取，設定頁的
   「HA 面板設定檔」→「重新載入」也有同樣效果。（`run-as` 適用於 debug 版。）

5. **日／夜房間背景（選用）**：依 [docs/rooms.md](docs/rooms.md) 的上游場景功能設定白天與夜間場景。

### 自動尋找 HA（mDNS）與設定精靈強化

在設定精靈的網址步驟（以及設定 →「家庭 HA」→「HA 網址」）點選「**自動尋找 Home Assistant**」，App 會透過
區網 mDNS（`_home-assistant._tcp`）掃描並列出找到的 Home Assistant 實例（名稱、網址與版本），點選即可直接填入網址。
若找不到實例，會提供常見候選網址（`http://homeassistant.local:8123` 與目前 Wi-Fi 閘道的 `8123` 埠）並提醒確認手機與 HA 在同一個 Wi-Fi。

設定精靈的連線測試通過後，會自動額外測試一次 WebSocket（5 秒逾時）：成功會顯示「即時推送可用」；若失敗（常見於部分反向代理），
會自動把 `dashboard.json` 的 `realtime` 改為 `"off"`（保留其餘欄位）切換為輪詢模式。精靈最後一步亦提供「開啟看板編輯器」按鈕。

### 看板編輯器

設定 →「家庭 HA」→「看板編輯器」可在 App 內以視覺化方式管理 `dashboard.json`，新增／排序按鈕、修改語音、設定家電與房間順序別名都不必手改 JSON 或使用 ADB：

- **按鈕**：從所有支援的 Home Assistant 網域（`light`、`switch`、`cover`、`fan`、`climate`、`vacuum`、`input_boolean`、`media_player`、`lock`、`scene`、`script`）挑選新增，支援 `↑`／`↓` 排序、編輯標籤／語音回饋（`spoken`／`spoken_off`）／動作／`state_entity` 與刪除。
- **家電**：自動篩選名稱或實體 ID 含 `status`／`狀態` 的 `sensor.*` 作為候選（亦可手動輸入），支援排序、改名與切換「待機時隱藏」。
- **房間**：調整溫濕度房間排序（`room_order`）與設定／清除房間顯示別名（`room_aliases`）。
- **即時預覽與保護**：頂端即時預覽每顆按鈕目前的狀態，支援最多 20 步復原、儲存前驗證（有問題會阻擋並提示）、未儲存關閉確認，且寫入時保留 `dashboard.json` 內既有的未知欄位。無法連上 HA 時仍會進入離線編輯模式。

### 在 App 內挑選按鈕

設定 →「家庭 HA」→「HA 面板設定檔」→「從 HA 挑選面板按鈕」會讀取 Home Assistant 的實體，列出可控制的項目
（light、switch、cover、fan、climate、vacuum、input_boolean、media_player、lock、scene、script），依類型與名稱排序，
dashboard.json 裡已有的按鈕會預先勾選。按「儲存」後，取消勾選的按鈕會移除，保留的按鈕維持原本的標籤、
動作與語音文字，新勾選的實體則以友善名稱加入。結果寫入 files/ha/dashboard.json，畫面立即重新載入，
不需要電腦或 ADB。

### 家電完成提醒、系統通知、未取出提醒與安靜時段

設定的家電從運轉中的狀態（例如 running、washing、drying、paused）變成完成狀態
（`announce_states`，預設 `finished`、`complete`、`done`）時，裝置會念出「標籤＋狀態」，例如「洗衣機已完成」。
每一輪只提醒一次，App 啟動時不提醒；在 `quiet_hours`（例如 `"23:00-06:00"`，可跨午夜）內或關閉語音回饋時不播報。

啟用 `appliance_notify`（公開版注重鎖屏隱私，預設 `false`）後，即使關閉語音或在 `quiet_hours` 期間，
家電完成仍會送出一次本機 Android 通知（安靜時段走靜音頻道 `ha_appliance_quiet`，一般時段走 `ha_appliance`），
並使用 `VISIBILITY_PRIVATE` 與不含家電細節的鎖屏公開摘要，並在私密通知提供「**已取出**」動作按鈕
（鎖屏不顯示該動作），點擊後僅取消該家電本次完成週期的未取出提醒與通知，不影響其他家電與下次運轉。
在看板編輯器的「家電」分頁即可開啟並點擊「允許通知」申請權限。

設定 `appliance_reminder_minutes`（有效 `0`–`240`，預設 `0` 停用）後，若家電持續停留在完成狀態超過指定分鐘，
會提醒一次並顯示可關閉提示（離開完成狀態自動重置；`quiet_hours` 內不打擾，結束後若仍未取出才提醒）。
洗碗機類家電會提示開門晾乾，其餘家電提示取出。

### 待機時鐘大小、防烙印位移、晚安模式與省電

`clock_scale`（0.8 到 1.6，預設 1.0）可放大待機時鐘；時鐘框會一起放大，日期往下移，不會被裁切。
`burn_in_shift`（預設 `true`）會依主題動態調整防烙印位移：`light` 最多 ±8dp、`high_contrast` 最多 ±6dp
且不降低文字透明度、`dark` 最多 ±4dp；`night_amber` 或省電模式每 2 分鐘移動一次，且面板內容容器也會小幅位移。

啟用 `night_mode` 後，在 `quiet_hours` 期間會自動調暗待機角落 HA 狀態列（`dim_alpha`，0.1–1.0，預設 `0.35`）
或隱藏該狀態列只留時鐘（`hide_ha_strip: true`），亦可選填降低螢幕亮度（`brightness`，0.01–1.0；省略則維持系統預設）。
開啟 HA 面板時會暫時恢復正常亮度。

啟用 `power_save`（`{ "enabled": true, "idle_minutes": 5, "brightness": 0.15 }`，`idle_minutes` `1`–`120`、
`brightness` `0.02`–`1.0`）後，閒置超時（未充電且電量低於 40% 時閒置時間減半，至少 1 分鐘）或在 `quiet_hours`
未互動時會加上深色省電遮罩並降低視窗亮度；操作底層待機房間畫面也會重設閒置時間（滑動節流、不消費觸控）。
遮罩開啟時的第一次觸控只喚醒並消費觸控，不會誤觸家電。亮度優先序為：互動 > 省電 > 晚安模式 > 系統預設。

### 連線錯誤與自動重連

無法連上 Home Assistant 時，面板會說明原因：權杖被拒（401/403）、連線逾時、找不到主機名稱、連線被拒（請檢查位址與連接埠）、
TLS/SSL 交握失敗、該位址不允許明文 HTTP，或該位址不是 Home Assistant 伺服器。若是暫時性失敗，會提早再次輪詢，
每次失敗後等待時間加倍（5 秒、10 秒、20 秒、40 秒，最多回到原本的 60 秒），HA 恢復後畫面能很快重新連上。
斷線期間面板會即時顯示「重新連線中，N 秒後重試」倒數與上次成功更新時間。權杖被拒時維持原本的輪詢間隔。

### 即時更新與離線快取

預設啟用即時更新（`"realtime": "auto"`），看板會連線至 Home Assistant 的 WebSocket API（`/api/websocket`）
接收即時狀態推送並立即觸發家電完成提醒，狀態列與角落狀態條前會顯示「`● 即時`」。即時連線模式下，
REST 輪詢會自動降為每 5 分鐘一次作為備援快照。若反向代理不支援 WebSocket，可在 `dashboard.json` 將
`"realtime"` 設為 `"off"` 改用原本的 60 秒輪詢模式。

預設啟用離線快取（`"offline_cache": true`），會將最近一次實體狀態節流（每分鐘最多一次）儲存在 App 私有目錄
（`files/ha/state-cache.json`），絕不上傳。App 啟動或 HA 重啟斷線期間，按鈕與狀態列會保留最後狀態並加上
「`離線快取 · <時間>`」前綴，待連線恢復後自動切回即時顯示。將 `"offline_cache"` 設為 `false` 可關閉並刪除既有快取檔。

### 主題、無障礙大字與語言

HA 面板支援五種視覺主題（`dashboard.json` 的 `theme` 欄位）：`"auto"`（預設，依系統深色模式切換）、
`"dark"`、`"light"`、`"high_contrast"`（黑底、純白字對比 ≥ 7:1、黃色作用中）與 `"night_amber"`
（純黑底、低藍光琥珀色文字，對比 ≥ 4.5:1）。設定 `night_theme`（`"off"` 或任一主題）後，於 `quiet_hours`
期間會自動切換至夜間主題，離開後恢復原主題。

無障礙大字（`text_scale`）支援 `"normal"`（1.0×）、`"large"`（1.3×，按鈕最小高度 64dp）與 `"extra_large"`
（1.6×，按鈕最小高度 80dp，單欄可捲動、文字可換行，並提供朗讀用 `contentDescription`）。主題、文字大小與夜間主題皆可在
**看板編輯器**頂端預覽區即時切換預覽。

HA 面板語系可透過 `language` 欄位獨立於主程式切換（僅影響 HA 面板）：`"auto"`（預設，依系統語系對應
`zh-TW`/`zh-Hant`/`zh-HK` → `zh-TW`、`ja` → `ja`、其餘 → `en`）、`"en"`、`"zh-TW"` 或 `"ja"`。
所有 `ha_` 面板字串均完整提供英、繁中、日三語系。

### 空調目標溫度

長按任一 `climate.*` 按鈕開啟詳細資訊對話框時，會顯示目前的目標溫度（讀取自 `attributes.temperature`
與 `attributes.target_temp_step`）以及「**－**」「**＋**」調整按鈕；點擊後會依步進四捨五入並限制在
7–35°C 範圍內，呼叫 `climate.set_temperature` 後立即重新整理狀態。

### 趨勢與每日摘要

預設啟用溫濕度趨勢（`"trends": true`），App 會將各房間溫濕度感測器以 5 分鐘為一格累積最近 24 小時紀錄，
僅保存在 App 私有目錄（`files/ha/climate-history.json`，每 10 分鐘最多寫入一次，絕不上傳）。
連線成功後，若本機歷史出現 30 分鐘以上的缺口，才會呼叫 Home Assistant 的 `/api/history/period/...` API
補齊缺口（每實體每小時最多一次）。面板會在狀態列下方為每個房間顯示「房間名、數值、趨勢箭頭、迷你方塊圖與折線迷你圖」；
待機角落狀態條僅加上趨勢箭頭（`↑`/`→`/`↓`）以維持精簡。將 `"trends"` 設為 `false` 可隱藏趨勢列並停止呼叫 history API。

啟用 `daily_summary`（`{ "enabled": true, "time": "21:30", "speak": false }`）後，每天到點時會在面板頂端顯示可關閉的
「**今日摘要**」卡片，彙整各房間今日溫濕度範圍與今日完成的家電清單（當日完成紀錄僅存於 App 私有目錄
`files/ha/appliance-log.json`，跨日自動清空）。若 `speak` 為 `true` 且不在 `quiet_hours` 內，會用語音播報前 3 行。
面板上方亦提供「**今日摘要**」按鈕可隨時查看，並可在看板編輯器的「房間」分頁直接設定。

### 可選的充電保護（電池保護）

dashboard.json 可加入 battery_guard 物件：enabled（預設 false）、battery_entity（顯示本畫面裝置的電池百分比感測器）、
plug_entity（供電給充電器的 switch.* 智慧插座）、low（預設 35）、high（預設 80）、announce（預設 false）。啟用後，電量低於 low 時開啟插座，
高於 high 時關閉插座；介於兩者之間不動作。狀態缺少或無法取得時不會切換插座。啟用且設定完整時，
狀態列會一併顯示目前電量與插座狀態（例如 `電量 62% · 插座開`）。將 `announce` 設為 `true` 時，成功切換插座會播報語音提示（遵守 `quiet_hours`）。

### 設定匯入／匯出（免 ADB）

在「**設定 → Home Assistant → 面板設定**」點選「**匯出設定**」即可透過 Android 系統檔案選擇器（SAF）
匯出 `dashboard.json`，點選「**匯入設定**」即可從本機匯入設定檔。匯出檔案絕不包含 HA 權杖（並會自動清除任何權杖／密鑰欄位）；
匯入前會驗證 JSON 語法、大小與設定欄位，若有錯誤會顯示明確原因，不會覆蓋既有設定。

### 更新

本版本不會檢查上游 muserooms/android 的發行版，因此不會提示安裝會取代本版本的上游 APK。
請從本版本自己的發行頁安裝新版。

### 版本與更新內容

長按狀態列（或在看板編輯器開啟「看板健康狀態」）並點選「**版本與更新內容**」，即可檢視目前安裝的
版本號、versionCode、是否為 debug 簽章的提示，以及英／繁中／日三語更新重點。升級至新版本後第一次開啟
HA 面板會顯示一次更新提示；全新安裝不會打擾，全程不連網也不自動下載更新。

### dashboard.json 欄位

| 欄位 | 說明 |
| --- | --- |
| `buttons` | `{ "label", "entity_id", "action"?, "spoken"?, "spoken_off"?, "state_entity"?, "confirm"? }`。`action` 可為 `auto`（預設）、`turn_on`、`turn_off`、`toggle`、`open`、`close`、`lock`、`unlock`、`start`、`return_to_base`、`dock`、`pause`、`stop`。切換後變成關閉／關上／上鎖／回充時，若有 `spoken_off` 就改念它。`state_entity` 為選填的 HA 實體 ID，可指定用來判斷按鈕高亮的狀態來源（例如讓 `script.*`／`scene.*` 按鈕反映電視或插座開關狀態）。`confirm` 為選填布林值，控制按下前是否跳出確認對話框（`lock.*` 預設 `true`，其餘預設 `false`）。長按任一按鈕可查看實體狀態與最後變更時間。 |
| `appliances` | `{ "entity_id", "label", "hide_when_idle"? }`，狀態列要顯示的家電狀態感測器。 |
| `state_labels` | 原始狀態（小寫）→ 顯示文字，例如 `"running": "運轉中"`。 |
| `idle_states` | 視為待機的原始狀態，預設 `power_off`、`off`、`idle`、`standby`、`none`。 |
| `all_idle_label` | 所有家電都待機且設定隱藏時，改顯示這段文字；留空則不顯示。 |
| `exclude_sensors` | 不分大小寫的子字串，符合的感測器不會出現在溫濕度格。預設 `battery`、`thermal`、`cpu`、`soc`、`電池`。 |
| `group_climate_by_room` | 同一房間的溫度與濕度合併顯示，預設 `true`。 |
| `max_climate_rooms` | 溫濕度格最多顯示幾個房間，預設 `6`。 |
| `room_order` | 選填的房間名稱陣列（比對時不分大小寫），列出的房間會依序排在最前面，其餘房間維持原順序排在後面。 |
| `room_aliases` | 選填的對照物件，鍵為原始房間名（不分大小寫）或感測器實體 ID，值為顯示名稱。 |
| `climate_sensors` | 選填的溫濕度感測器實體 ID 白名單；非空時只顯示這些感測器，且狀態為 `unavailable` 或 `unknown` 時會顯示「離線」而不隱藏；留空則維持自動偵測。 |
| clock_scale | 待幾時鐘放大倍率，0.8–1.6，預設 1.0。 |
| burn_in_shift | 每分鐘將時鐘與 HA 狀態列移動幾個像素，預設 true。 |
| announce_on_finish | 家電完成時語音提醒，預設 true。 |
| announce_states | 視為完成的原始狀態，預設 finished、complete、done。 |
| quiet_hours | "HH:MM-HH:MM"（可跨午夜），此時段內不播報完成提醒。選填。 |
| battery_guard | 可選的充電保護：{ enabled, battery_entity, plug_entity, low, high, announce? }。預設停用（`announce` 預設 `false`，遵守 `quiet_hours`）。 |
| `night_mode` | 選填的晚安模式（於 `quiet_hours` 期間生效）：`{ enabled, dim_alpha?, hide_ha_strip?, brightness? }`。預設停用（`dim_alpha` 0.35、`hide_ha_strip` `false`、`brightness` 省略為系統預設）。 |
| `realtime` | 即時 WebSocket 模式：`"auto"`（預設）會連線 `/api/websocket` 並將 REST 輪詢降為每 5 分鐘備援；反向代理不支援 WebSocket 時可設為 `"off"` 僅用輪詢。 |
| `offline_cache` | 是否將最後實體狀態快取於 App 私有目錄（`files/ha/state-cache.json`），絕不上傳，供啟動與斷線期間顯示。預設 `true`；設為 `false` 時會刪除既有快取檔。 |
| `trends` | 是否顯示溫濕度趨勢箭頭、迷你圖並以本機 24 小時紀錄（`files/ha/climate-history.json`）搭配缺口補洞（`/api/history/period`）。預設 `true`。 |
| `daily_summary` | 選填的每日摘要卡設定：`{ enabled, time?, speak? }`（預設 `{ enabled: false, time: "21:30", speak: false }`）。顯示今日溫濕度範圍與完成家電清單；`speak: true` 於非安靜時段語音播報前 3 行。 |
| `theme` | 面板主題：`"auto"`（預設，跟隨系統深色模式）、`"dark"`、`"light"`、`"high_contrast"`（黑底、純白字對比 ≥ 7:1、黃色作用中）或 `"night_amber"`（純黑底、琥珀色文字對比 ≥ 4.5:1）。 |
| `language` | HA 面板語系覆寫（僅影響 HA 面板）：`"auto"`（預設）、`"en"`、`"zh-TW"` 或 `"ja"`。 |
| `appliance_notify` | 家電完成時是否送出本機 Android 通知（安靜時段走靜音頻道、鎖屏不顯示家電細節）。預設 `false`。 |
| `appliance_reminder_minutes` | 家電持續處於完成狀態超過指定分鐘後提醒一次（`0`–`240`，預設 `0` 停用；安靜時段延後至結束後提醒）。 |
| `text_scale` | 無障礙文字大小：`"normal"`（1.0×）、`"large"`（1.3×，按鈕最小 64dp）或 `"extra_large"`（1.6×，按鈕最小 80dp）。預設 `"normal"`。 |
| `night_theme` | 選填的 `quiet_hours` 夜間主題覆寫：`"off"`（預設）或任一支援的主題名稱。 |
| `power_save` | 選填的待機省電設定：`{ enabled, idle_minutes?, brightness? }`（預設 `{ enabled: false, idle_minutes: 5, brightness: 0.15 }`，`idle_minutes` `1`–`120`、`brightness` `0.02`–`1.0`）。 |
| `watchdog` | 異常自動恢復 watchdog：`{ enabled?, silent_minutes? }`（預設 `{ enabled: true, silent_minutes: 15 }`，`silent_minutes` `2`–`240`）。連續靜默重建時等待時間逐步加倍（上限 60 分鐘或 `silent_minutes`），收到新事件即重置；`auth_invalid` 或 `realtime: "off"` 不自動重連，每 10 分鐘最多重建 5 次。長按狀態列或在編輯器點「看板健康狀態」可檢視恢復紀錄並手動立即重連。 |
| `memory_guard` | 舊機省記憶體保護：`{ enabled?, max_entities?, max_history_entities? }`（預設 `{ enabled: true, max_entities: 600, max_history_entities: 64 }`，`max_entities` `100`–`5000`、`max_history_entities` `8`–`512`）。裁剪時永遠保留看板直接使用的實體，優先保留溫濕度感測器，回應系統記憶體壓力並合併高頻即時畫面重繪。 |
| `widget` | 桌面小工具設定：`{ enabled?, privacy?, follow_display? }`（預設 `{ enabled: true, privacy: true, follow_display: true }`）。`follow_display: true` 時跟隨看板實際生效主題（含 `quiet_hours` 夜間主題）與 `text_scale` 大字設定（大字自動精簡行數並保留過期提示）；`privacy: true` 時只顯示一般標題與「點擊開啟看板」，並刪除詳細快照（`files/ha/widget-snapshot.json`）。可由面板「小工具」按鈕或編輯器免 ADB 釘選至桌面。 |
| `lock_screen_shortcuts` | 選填的常駐靜音快捷通知（`ha_quick_access`、`IMPORTANCE_LOW`），提供「開啟看板」與前 2 顆按鈕快捷（點擊一律開啟面板並再次確認後才執行；鎖屏公開版本不顯示按鈕名稱或家庭狀態）。預設 `false`。同時管理 `ha_` 前綴動態啟動器快捷，保留其他既有快捷。 |

HA 權杖只存在 App 私有偏好設定中，不會寫入面板設定檔或記錄檔。

## 建置

```sh
./gradlew testDebugUnitTest assembleDebug
```

Debug APK 會產生在 `app/build/outputs/apk/debug/app-debug.apk`。

若要以示範資料重新產生 README 截圖：

```sh
./scripts/generate-readme-screenshots.sh
```

## Upstream documentation / 上游文件

See [docs/README.md](docs/README.md) and the original README ([docs/upstream-README.md](docs/upstream-README.md)).
