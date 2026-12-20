# AGENTS.md — 開發規範（給所有 AI 與開發者）

本專案會由 Claude 與 ChatGPT Codex 等不同 AI 交替開發，接手者**沒有前一次對話的記憶**。本目錄下的五份文件就是交接的全部依據。

## 0. 交接文件（必讀順序）

| 文件 | 內容 | 何時更新 |
|---|---|---|
| `HANDOFF.md` | 目前任務、分支、最新 commit、未提交變更、測試結果、接手注意 | **每次暫停開發前**（必做） |
| `AGENTS.md` | 本檔：規範、限制、禁止任意修改的功能、建置測試 | 規則改變時 |
| `ARCHITECTURE.md` | 架構、檔案用途、資料流、演算法 | 新增/改動模組或演算法後 |
| `PROGRESS.md` | 版本、已完成/未完成、已知問題、下一步 | 每次發版或完成重要功能後 |
| `DECISIONS.md` | 技術決策、修改原因、失敗方案 | 做出（或推翻）重要決策時 |

規則：
- 開工前依序讀 `HANDOFF.md` → `AGENTS.md` → 需要時再讀其他三份。
- 完成重要功能後更新 `PROGRESS.md`（必要時加 `DECISIONS.md`／`ARCHITECTURE.md`）；暫停前一定更新 `HANDOFF.md`。
- 文件用**繁體中文**、精簡；只有對話才知道的事（使用者的決定、實測結果、踩過的坑）一定要寫進來。
- **不得記錄密碼、Token、API Key、簽章金鑰內容**。本 repo 是公開的：也不要寫個人 Email、Firebase 帳號 UID、本機路徑等個資。維護者的私人營運筆記不在本 repo；需要時直接問維護者。
- 文件與程式一起納入 Git；文件更新可以和功能 commit 放一起，或單獨 commit。

## 1. 溝通與誠實

- 回覆、commit 訊息、Release 說明、App 內文字一律繁體中文（台灣用語）。
- commit 訊息會直接變成 Release 說明（CI 取 commit message），寫成使用者看得懂的變更說明，不要寫「fix bug」。一個需求一個 commit。
- **沒在手機或模擬器跑過的，一律寫「未實測」**；推測要標「推測（未證實）」。
- 需求有歧義時，照最可能的解讀做，並說明「我理解成 X」。改變行為規則的（何時開麥克風、誰有權限）先用一句話寫出規則讓維護者確認，確認後寫進 `DECISIONS.md`。

## 2. 分支與發版

- **合併或推送到 `main` 前一定先問維護者**（含純文件，12/20 決定）。
- `main` = 正式版。**每次 push 到 main 都會觸發 CI、吃一個版本號並發正式 Release**（App 內更新會推給所有使用者）。
  - 純文件 commit 推 main 時在 commit 訊息加 `[skip ci]`，避免白發一版。
- 新功能流程：開分支 → 用 `workflow_dispatch`（`dev=true`）在該分支編譯 → 發 pre-release `karaoke-dev-N`（套件名 `com.tim.karaoke.dev`，可與正式版並存）→ 維護者實測 OK → 合併 `main` 發正式版。維護者明說「測過可直接發」才可以略過 dev。
  - 觸發：`gh api -X POST repos/<owner>/karaoke-practice/actions/workflows/build.yml/dispatches -f ref=<分支> -f inputs[dev]=true`
- 版本號 = GitHub Actions `run_number`（`versionName 0.1.N`、`versionCode 100+N`），失敗的編譯也吃號。**回報時以實際 Release 號碼為準**，不要預估。
- 一定要等 CI 結果再回報；失敗就讀 log 修好再觸發。
- 多個 AI/對話可能同時在不同分支開發：**不要直接改別人的分支**；開自己的分支，用 PR 交付。

## 3. 建置與測試

| 動作 | 指令 |
|---|---|
| 單元測試（JVM，CI 必跑） | `gradle :app:testReleaseUnitTest` |
| 本機編譯（不用共享歌庫） | `cp app/google-services.json.example app/google-services.json && gradle :app:assembleDebug` |
| 正式編譯 | CI（`.github/workflows/build.yml`，JDK 17、Gradle 8.11.1） |

- 雲端容器通常沒有 Android SDK，**編譯以 CI 為準**。
- 有純邏輯（演算法、解析、計分）就寫 JVM 測試，放 `app/src/test/`。
- 機密（`app/google-services.json`、`keystore/`、`*.jks`、`signing.properties`）已在 `.gitignore`，CI 由 secrets 還原。**不要提交**。設定方式見 `docs/SETUP.md`。

### 實機／模擬器測試注意
- 維護者常用多台模擬器 24 小時「排隊錄歌」。**開模擬器測試前先確認那台沒在錄**：開錄音會搶走 MediaProjection，中斷維護者正在跑的錄製（曾發生）。
- 錄歌中**不要開設定畫面再按返回**：曾發生四台錄音同時停止，原因未查明。
- 自動操作模擬器時，每一步截圖確認真的有在播／有在動。

## 4. 禁止任意修改（要改先問維護者，並記進 DECISIONS.md）

| 項目 | 原因 |
|---|---|
| 套件名 `com.tim.karaoke`、簽章流程（`REQUIRE_SIGNING`、signing.properties/環境變數） | 換了就不能覆蓋安裝、Firebase 指紋失效 |
| 歌曲識別：`LyricsFetcher` 正規化識別碼、songId＝「歌名\|歌手」MD5、`companion/<id>/` 資料夾名 | 改了本機與共享歌庫全部對不到 |
| `firestore.rules` 與 App 寫入欄位（`hasOnly` 白名單） | 規則要由維護者到 Firebase 主控台發布；App 多寫欄位會被拒 |
| 一般使用者不能 list `songs`（防整包下載）、versions 查詢 ≤5 筆 | 安全規則的一部分 |
| 音準線格式：UltraStar TXT、BPM 1500（1 beat = 10 ms）、音高 0 = C4 | 共享歌庫、桌面版共用 |
| 錄歌模式只認 v3：版本的 `algo:"v3"`／本機 `algo.txt`；一般使用者照用舊線 | 維護者決定全部用 v3 重錄（12/19） |
| 學旋律演算法參數（`LearnV3`、`NoteGenerator`） | 由 Python 原型調好再移植，見 DECISIONS「演算法外包」；新版本以開關並存、不直接取代 |
| 收音規則：只有「跟唱畫面＋收音開」或「懸浮顯示＋收音開」且播放中才開麥克風；暫停/隱藏 >1.5 秒關（麥克風學旋律除外） | 維護者定的耗電規則 |
| 偏移：歌詞偏移每首分開；音準線偏移記「最後手動值」當新歌預設（`n_default`），重設不回 0 | 維護者要求 |
| 歌名判斷：以媒體資訊為準，只有「車載歌詞」樣式才用通知列；兩者不一致 8 秒仍不符就跳過 | 曾因「一律用通知列」錯存音準線 |
| 認領防撞歌（Firestore 交易、15 分鐘）、連續跳過 50 首自動停止 | 多台同時錄 |
| 評分曲線：原始 0～60→0～80、60～100→80～100 | 維護者要求 |
| 網路：明文 http 只開 `mobilecdn.kugou.com`；**酷狗網址一律用手機 UA** | 桌機 UA 會被轉到 http 被 Android 擋 |
| 懸浮鎖定用 `FLAG_NOT_TOUCHABLE` 觸控穿透；解鎖只能從通知列或 App | 鎖定後懸浮窗不能吃觸控 |
| README 的許願文案（不承諾錄製日期） | 維護者定稿 |

## 5. Android 陷阱（實際踩過）

- Android 15 edge-to-edge：內容要避開系統列（`Insets.kt`）；三星 One UI 會多出標題列。
- Android 14+ 前景服務：背景時不能重開 microphone／mediaProjection 前景服務，懸浮窗權限不算豁免。
- 三星在沒有前景服務時會收掉程序：不能假設某個 Activity 活著，每個入口都要能自己載入資料（例：懸浮窗自己查共享歌庫）。
- 播放器不支援 seek（Spotify 免費版）要防護；清單資料變動中捲動會越界當機。
- 錄其他 App 聲音要 MediaProjection（系統同意畫面）＋前景服務，對方 App 可禁止被錄（收到靜音）。
- 酷狗的 App 連結、網頁、歌單介面都不是官方公開 API，改版可能失效，失效要回傳原因、不硬闖。

## 6. 給 AI 的工作方式

- 會變的資訊（Android 限制、Play 政策、第三方網頁格式）要上網查證，不要憑記憶。
- 找不到原因的 bug：不要猜著改，先做「診斷版」（事件記錄、畫面上直接顯示原因），用記錄證實根因再修。
- 演算法大改先在 Python（numpy）原型驗證，再翻成 Kotlin 並加開關、用 App 內「學旋律比對測試」並排比較。
