# 自行編譯與設定

本 repo **不含**以下機密檔，請自己準備：

| 檔案 | 用途 | 放哪裡 |
|---|---|---|
| `app/google-services.json` | 連到你自己的 Firebase 專案 | 本機放 `app/`；CI 用 secret `GOOGLE_SERVICES_JSON` |
| 簽章金鑰 `.jks` | 固定簽章，才能覆蓋安裝更新 | 本機放 `keystore/` + `keystore/signing.properties`；CI 用 secrets |

兩者都已列在 `.gitignore`，**不要提交**。

## 1. 只想編譯、不用共享歌庫

```bash
cp app/google-services.json.example app/google-services.json
gradle :app:assembleDebug
```
可以練唱、看歌詞；登入與共享歌庫會失敗。

## 2. 建立自己的 Firebase（要用共享歌庫時）

1. [Firebase 主控台](https://console.firebase.google.com/) 新增專案（Spark 免費方案即可）。
2. 新增 Android 應用程式，套件名稱填 `com.tim.karaoke`（若要改套件名稱，同時改 `app/build.gradle.kts` 的 `applicationId`）。
3. 填入你簽章金鑰的 **SHA-1 與 SHA-256**（`keytool -list -v -keystore 你的.jks`），Google 登入需要。
4. 下載 `google-services.json` 放到 `app/`。
5. Authentication → 登入方式 → 啟用 **Google**。
6. Firestore Database → 建立資料庫（正式版模式）→「規則」分頁整份換成本 repo 的 [`firestore.rules`](../firestore.rules) → 發布。
7. 用 App 登入一次，到 Authentication「使用者」複製你的 **UID**；Firestore 新增集合 `roles`，文件 ID＝你的 UID，欄位 `role`（字串）＝`owner`。之後可在 App「共享歌庫 → 管理員」新增管理員。

## 3. 簽章金鑰

```bash
keytool -genkeypair -v -keystore keystore/release.jks -alias release -keyalg RSA -keysize 2048 -validity 10000
```

本機編譯：建立 `keystore/signing.properties`
```
storeFile=release.jks
storePassword=你的密碼
keyAlias=release
keyPassword=你的密碼
```
沒有這個檔時會用 debug 簽章（每台電腦不同，不能互相覆蓋安裝）。

## 4. GitHub Actions 自動編譯（選用）

Repo → Settings → Secrets and variables → Actions，新增：

| Secret | 內容 |
|---|---|
| `GOOGLE_SERVICES_JSON` | `google-services.json` 全文 |
| `KEYSTORE_BASE64` | `base64 -w0 keystore/release.jks` 的輸出 |
| `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` | 同上 |

- 推到 `main` 或手動執行 workflow 就會編譯，版本號＝`0.1.<run_number>`。
- 有簽章 secrets 時才會發 Release（tag `karaoke-build-N`）；App 內「檢查更新」會自動讀**這個 repo** 的 Releases（編譯時帶入 `GITHUB_REPOSITORY`）。公開 repo 不需要金鑰；私人 repo 要在 App 貼唯讀的 fine-grained token。
- 本機編譯要啟用 App 內更新：`gradle :app:assembleRelease -PupdateRepo=你的帳號/你的repo`。
