# MuseRooms HA

**English** · [繁體中文](#繁體中文)

MuseRooms HA is a fork of [muserooms/android](https://github.com/muserooms/android) that adds a local
Home Assistant control panel and a live status strip to the MuseRooms standby screen.

It is an independent project and is not affiliated with or endorsed by the upstream authors.
Licensed under the MIT License (see [LICENSE](LICENSE)); the upstream copyright notices are kept.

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

### Appliance finish announcements and quiet hours

When a configured appliance goes from an active state (for example running, washing, drying,
paused) to a finished state (announce_states, default finished, complete, done), the
device speaks "[label] [state]", for example "Washer Finished". It announces once per cycle, never
on app start, and stays silent during quiet_hours (for example "23:00-06:00", which may cross
midnight) or when voice feedback is off.

### Standby clock size, burn-in shift and night mode

clock_scale (0.8 to 1.6, default 1.0) enlarges the standby clock; its box grows with it and the
date moves down so nothing is clipped. With burn_in_shift (default true), the clock and the HA
status strip move by a few pixels once a minute to reduce burn-in on screens that stay on all day.

With `night_mode` enabled, during `quiet_hours` the standby HA strip is dimmed (`dim_alpha`, 0.1–1.0,
default `0.35`) or hidden (`hide_ha_strip: true`, leaving only the clock), and screen brightness can
optionally be lowered (`brightness`, 0.01–1.0; omitted keeps system brightness). Opening the HA panel
temporarily restores normal brightness.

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

### Themes & languages

The HA panel supports four visual themes (`theme` in `dashboard.json`): `"auto"` (default, follows
Android dark mode), `"dark"`, `"light"`, and `"high_contrast"` (pure black background, white text
with ≥ 7:1 contrast, and vivid yellow active state). You can switch and preview all four themes live
at the top of the **Dashboard editor**; changing the theme rebuilds the panel on reload.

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
| `theme` | Panel color theme: `"auto"` (default, follows system dark mode), `"dark"`, `"light"`, or `"high_contrast"` (black background, white text ≥ 7:1 contrast, yellow active). |
| `language` | HA panel language override (affects only the HA panel): `"auto"` (default), `"en"`, `"zh-TW"`, or `"ja"`. |

The HA token is stored only in the app's private preferences and is never written to the dashboard
file or logs.

## Build

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

---

# 繁體中文

MuseRooms HA 是 [muserooms/android](https://github.com/muserooms/android) 的分支，在 MuseRooms
待機畫面加上本機 Home Assistant 控制面板與即時狀態列。

本專案為獨立分支，與上游作者沒有隸屬或背書關係。採用 MIT 授權（見 [LICENSE](LICENSE)），並保留上游的著作權聲明。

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

### 家電完成語音提醒與安靜時段

設定的家電從運轉中的狀態（例如 running、washing、drying、paused）變成完成狀態
（announce_states，預設 finished、complete、done）時，裝置會念出「標籤＋狀態」，例如「洗衣機已完成」。
每一輪只提醒一次，App 啟動時不提醒；在 quiet_hours（例如 "23:00-06:00"，可跨午夜）內或關閉語音回饋時不播報。

### 待機時鐘大小、防烙印位移與晚安模式

clock_scale（0.8 到 1.6，預設 1.0）可放大待機時鐘；時鐘框會一起放大，日期往下移，不會被裁切。
burn_in_shift（預設 true）開啟時，時鐘與 HA 狀態列每分鐘移動幾個像素，降低長時間顯示造成的烙印。

啟用 `night_mode` 後，在 `quiet_hours` 期間會自動調暗待機角落 HA 狀態列（`dim_alpha`，0.1–1.0，預設 `0.35`）
或隱藏該狀態列只留時鐘（`hide_ha_strip: true`），亦可選填降低螢幕亮度（`brightness`，0.01–1.0；省略則維持系統預設）。
開啟 HA 面板時會暫時恢復正常亮度。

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

### 主題與語言

HA 面板支援四種視覺主題（`dashboard.json` 的 `theme` 欄位）：`"auto"`（預設，依系統深色模式切換）、
`"dark"`、`"light"` 與 `"high_contrast"`（黑底、純白字對比 ≥ 7:1、黃色作用中）。在**看板編輯器**
頂端預覽區可直接切換並即時預覽四種主題；設定變更重載後面板會即時重建套用。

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
| `theme` | 面板主題：`"auto"`（預設，跟隨系統深色模式）、`"dark"`、`"light"` 或 `"high_contrast"`（黑底、純白字對比 ≥ 7:1、黃色作用中）。 |
| `language` | HA 面板語系覆寫（僅影響 HA 面板）：`"auto"`（預設）、`"en"`、`"zh-TW"` 或 `"ja"`。 |

HA 權杖只存在 App 私有偏好設定中，不會寫入面板設定檔或記錄檔。

## 建置

```sh
./gradlew testDebugUnitTest assembleDebug
```

Debug APK 會產生在 `app/build/outputs/apk/debug/app-debug.apk`。

## Upstream documentation / 上游文件

See [docs/README.md](docs/README.md) and the original README ([docs/upstream-README.md](docs/upstream-README.md)).
