# CLAUDE.md

本專案由 Claude 與 ChatGPT Codex 等 AI 交替開發。**一律遵循 [`AGENTS.md`](AGENTS.md) 的規範**（AGENTS.md 是所有 AI 共用的唯一規範來源，本檔只補充要點）。

開工前：
1. 讀 `HANDOFF.md`（目前任務、分支、注意事項），再讀 `AGENTS.md`。
2. 需要時讀 `ARCHITECTURE.md`（架構/演算法）、`PROGRESS.md`（進度/待辦）、`DECISIONS.md`（決策與失敗方案）。

工作中與結束時：
- 完成重要功能（發 dev 版、合併正式版、定案的決策）後，更新 `PROGRESS.md`，必要時更新 `DECISIONS.md`、`ARCHITECTURE.md`。
- **每次暫停開發前更新 `HANDOFF.md`**：任務、改到哪裡、未完成、測試結果、分支、最新 commit、未提交變更、接手注意。
- 文件用繁體中文、精簡；保留只有對話才知道的資訊（使用者決定、實測結果、踩過的坑）。
- 不記錄密碼、Token、API Key；本 repo 公開，也不寫個人 Email、帳號 UID、本機路徑。
- 文件變更要 commit 進 Git；只改文件推 main 時加 `[skip ci]`。
