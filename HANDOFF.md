# HANDOFF.md — 接手狀態

> **每次暫停開發前更新本檔。** 最後更新：2026-12-20 16:xx（台灣時間），由 Claude 建立交接機制時寫入。

## 1. 目前正在執行的任務

### A. 酷狗歌單連結讀完整歌單（另一個開發對話負責）
- 分支：`claude/project-thread-oqer71`（從 main `86e2faa` 開出），**未合併 main**。
- 最新 commit：`56a7dbb` 修正酷狗電腦版分享連結在手機上讀取失敗（前一個 `e102853` 酷狗歌單連結可讀整張歌單）。
- 改動：`PlaylistImport.kt`（短網址轉址、collection id、簽章歌單介面分頁讀、手機 UA、`Result.note`、上限 1000）、`CompanionActivity.kt`、`app/build.gradle.kts`（`testImplementation org.json`）、新增 `PlaylistImportTest.kt`。
- 發佈：`karaoke-dev-30`（v0.1.30-dev）。CI 單元測試通過。
- 測試結果：雲端用手機 UA 轉址兩種連結都正確；介面讀到 318/318 首。**App 內未實測**（維護者當時在用模擬器錄歌，沒去動）。v0.1.29-dev 維護者實測失敗（原因已修，見 DECISIONS）。
- 尚未完成：等維護者在「歌單連結轉排隊錄歌」貼 t1 連結確認首數、歌名 → OK 就合併 main 發正式版。手機 `gcid` 連結解碼未做（需維護者允許才測）。

### B. 建立跨 AI 交接機制（本次）
- 分支：`claude/project-thread-lkrv1k`，新增 AGENTS/ARCHITECTURE/PROGRESS/DECISIONS/HANDOFF/CLAUDE.md，README 架構段改指向 ARCHITECTURE.md。**未改任何程式**。以 PR 交付。

## 2. Git 狀態
| 項目 | 值 |
|---|---|
| 正式分支 | `main`，最新 `86e2faa`（v0.1.28 錄歌模式全部用 v3 重錄） |
| 進行中分支 | `claude/project-thread-oqer71`（`56a7dbb`）、`claude/project-thread-lkrv1k`（本交接文件） |
| 已合併/舊分支 | `claude/kugou-queue`、`claude/learn-v3`、`claude/v3-rerecord`、`claude/project-thread-h1itzp`（內容都已在 main） |
| 未提交變更 | 無（雲端容器每次重新 clone，未 push 的東西會消失） |

## 3. 接手注意
1. **合併 main 會直接發正式版給所有使用者**。只合併維護者實測過的；純文件用 `[skip ci]`。
2. 兩個分支都從 `86e2faa` 開出、互不碰同一檔案（交接文件只動 `*.md`），合併順序不拘；若 HANDOFF/PROGRESS 衝突，以較新的實際狀態為準。
3. A 合併後請更新：`PROGRESS.md`（正式版號、把歌單連結移到已完成）、`DECISIONS.md`（若有新發現）、本檔。
4. 模擬器在錄歌時不要去動（見 AGENTS.md §3）。
5. 維護者 12/19 交代的三項修改與「開設定停錄」問題還沒做，見 `PROGRESS.md` 待辦。
6. Windows 桌面版在維護者私人 repo，有自己的交接文件；改音準線/歌詞格式前要考慮相容。
