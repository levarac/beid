# App Privacy — iOS 1.1 の申告内容

**2026年12月22日、App Store Connect で次の回答を公開し、保存内容を確認した。**
収集するデータは **Other Data Types、User ID、Other Usage Data** の3種類。いずれも「ユーザーに紐づかない」（Not Linked）とし、アプリの機能（App Functionality）にのみ使う。トラッキングには使わない。

1.0 の申告から Coarse Location を外した。診断の共有は無効のため、Other Diagnostic Data も申告しない。
Issue は [levarac/beid#468](https://github.com/levarac/beid/issues/468)。iOS の申告は #689 からここへ移した。
Google Play は Android（v1.2）の範囲で、[Data safety 回答案](../google-play/data-safety.md) に分けてある。
申告・公開ポリシー・初回送信前の表示・公開 API の対応は [privacy-correspondence.md](privacy-correspondence.md) にある。

## 申告する収集データ

以下の3行がストアの回答とアプリのマニフェスト（`ios/Beid/PrivacyInfo.xcprivacy`）に対応する。
`scripts/tests/test_privacy_labels_manifest.py` が両者を突き合わせ、食い違うと PR CI が落ちる。
表の列名・トークンは、その検査が読む。変える時は検査も一緒に直す。

| App Store Connect の項目 | マニフェストの値 | ユーザーに紐づく | トラッキング | 目的 | 状態 | 根拠 |
| --- | --- | --- | --- | --- | --- | --- |
| Other Data Types | `NSPrivacyCollectedDataTypeOtherDataTypes` | No | No | `NSPrivacyCollectedDataTypePurposeAppFunctionality` | 申告 | 観測した回転 ID の集合（近接の証拠）。`shared/src/commonMain/kotlin/org/levarac/parallax/observation/MutualSensingObservation.kt:55,63-65`、`ios/Beid/Sensing/ReportSubmissionRuntime.swift:764,774`（B3） |
| User ID | `NSPrivacyCollectedDataTypeUserID` | No | No | `NSPrivacyCollectedDataTypePurposeAppFunctionality` | 申告 | イベントごとの署名公開鍵（observer、`MutualSensingObservation.kt:78,89`、導出 `ios/Beid/Sensing/SensingCryptography.swift:138-140`）、自分の回転 ID（subject、`:80,91`）、参加コミットメント（`:57,68-70`、生成 `ios/Beid/Sensing/SensingCoordinator.swift:4677-4678`）（B3） |
| Other Usage Data | `NSPrivacyCollectedDataTypeOtherUsageData` | No | No | `NSPrivacyCollectedDataTypePurposeAppFunctionality` | 申告 | どのイベントのどの時間窓かの記録。event ID（context、`MutualSensingObservation.kt:77,88`）、観測時刻（`:79,90`、`ReportSubmissionRuntime.swift:628,771`）、ENIN（`:54,62`）（B3） |

### 全体の宣言

| マニフェストのキー | 値 | 根拠 |
| --- | --- | --- |
| `NSPrivacyTracking` | `false` | トラッキング用の SDK と ATT・広告 ID の呼び出しが無い（`ios/Beid.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved` は Barnard、MetaMask SDK、その依存の 2 つだけ。広告・解析 SDK の import は `ios/`・`shared/src` に無い）。ストアの回答は「トラッキングに使わない」。第三者による二次利用の確認は D6。送信先が Levarac の operator だけであることは D7 |
| `NSPrivacyTrackingDomains` | `[]` | 同上 |

マニフェストの置き場所は `ios/Beid/PrivacyInfo.xcprivacy`。Beid ターゲットだけが含み、Lab は除外している（`ios/project.yml:260`。Lab は送信 OFF、`:311`）。

## 申告しない種類

| 項目 | 判断 | 根拠 |
| --- | --- | --- |
| Contact Info（名前・メール・電話・住所） | 収集しない | 観測の本文に欄が無い（B3）。サインアップ・プロフィール・ユーザー名が無いことはストア説明にも書いてある（`docs/app-store/version/1.1/en-US.json` の description） |
| Health & Fitness、Sensitive Info、Purchases | 収集しない | HealthKit・StoreKit の import が無い。アプリ内課金が無い |
| User Content（写真・メッセージ等） | 収集しない | 写真・連絡先・入力した文章を送る処理が無い。イベントコードの扱いは D5。 |
| Browsing History | 収集しない | Web 閲覧の履歴を持たない。ポリシーを開くのは外部ブラウザ（`ios/Beid/Navigation/RootView.swift:186`、`AccountSheetView.swift:42`） |
| Financial Info | 収集しない | v1.1 にウォレット接続の画面が無く（W1）、決済の処理も無い |
| Coarse Location | 収集しない（D1） | 位置情報の framework の import が `ios/`・`shared/src` に無く、Info.plist の用途文字列は Bluetooth とカメラだけ（`ios/project.yml:119-121`）。イベント定義に位置の欄が無い（`shared/src/commonMain/kotlin/org/levarac/parallax/registry/EventDefinitionModels.kt`）。アプリ内でも「GPS を読まず、位置を記録も送信もしない」と説明している（`ios/Beid/Views/AboutSensingView.swift:187-188`）。参加したイベントから居場所を推測できる場合があることは、公開ポリシーが説明している（levarac.org の `privacy.html:41`。公開した版は 2026-12-11 の `1fb68f884a6275e2d6427d2258a85086c82d4272`） |
| Precise Location | 収集しない | 位置情報の API を使わない（上の Coarse Location の行） |
| Usage Data → Product Interaction、Advertising Data | 収集しない | 解析・広告の SDK が無い（`Package.resolved`）。 |
| Diagnostics → Crash Data、Performance Data | 収集しない | クラッシュ・性能データを送る処理が無い。ログは端末の統合ログ（`os.Logger`）に出る。サポート情報は利用者が共有シートで渡す時だけ出る（`AccountSheetView.swift:53-55`、`docs/support-bundle.md`）。受信側の IP の扱いは D6 |
| Device ID | 収集しない（Maintainer 決定 2026-12-10、D3） | 端末の秘密は端末の中に留まり、OS の識別子（広告 ID、ベンダー ID など）を読まない（`ios/`・`shared/src` に `identifierForVendor`・`advertisingIdentifier` の呼び出しが無い）。端末から出るのはイベントごとに異なる署名鍵で、申告済みの観測データ（User ID、Other Data Types）に含まれる。Bluetooth では、近くの端末がイベントごとに異なる 4 バイトの短い ID（そのイベントの間は変わらない）を読み取れるが、これを読むのは近くの端末で、アプリは operator に送らない（観測の項目に入っていない。`shared/src/commonMain/kotlin/org/levarac/parallax/observation/MutualSensingObservation.kt:52-101`、[privacy-correspondence.md](privacy-correspondence.md) の P8） |
| Surroundings、Body | 収集しない | 使うセンサーは Bluetooth だけ。カメラは主催者が会場リンクの QR を読む時だけで、画像は送らず保存もしない（`ios/Beid/Views/VenueLinkScannerView.swift`） |

## 判断の根拠

以下はイベントの観測についての判断。診断は別に扱う。

- **D1 Coarse Location は申告しない（取り下げ）。** Maintainer の決定（2026-12-11）。位置を読む・送る処理が無く、アプリ内でも「位置は扱わない」と説明している（`ios/Beid/Views/AboutSensingView.swift:187-188`）。2026-09-27 の判断（event ID が会場と時刻に結び付く）は、ストアの申告ではなく公開ポリシーの説明で扱う。公開ポリシーは「参加したイベントから居場所を推測できる場合がある」と書いている（levarac.org の `privacy.html:41`、2026-12-11 公開の `1fb68f884a6275e2d6427d2258a85086c82d4272`）。マニフェストと上の表から Coarse Location を外した。
- **D2 3種類とも「ユーザーに紐づかない」とする。** 2026年12月22日に Maintainer が決定した。アカウントは不要で、氏名やメールアドレスも集めない。署名鍵はイベントごとに異なり、Levarac は鍵と個人の身元を結びつける情報を持たない。公開された観測から、同じイベント内で同じ端末が送った記録をたどることはできる。
- **D3 Device ID は申告しない（決定済み、選ばない）。** Maintainer の決定（2026-12-10）。理由: 端末の秘密は端末の中に留まり、OS の識別子を読まず、端末から出るのはイベントごとに異なる署名鍵で、申告済みの観測データに含まれる。Bluetooth で近くの端末が読み取れる、イベントごとに異なる 4 バイトの短い ID（そのイベントの間は変わらない）とイベントコードから作る短い符号は、読むのが近くの端末で、アプリは operator に送らない（観測の項目に入っておらず、端末の外で運営側が受け取るデータではない。`shared/src/commonMain/kotlin/org/levarac/parallax/observation/MutualSensingObservation.kt:52-101`、P8・P9）ので、申告の対象にしない。マニフェストと上の表に `NSPrivacyCollectedDataTypeDeviceID` は足さない。
- **D4 Contacts は申告しない（決定済み）。** 連絡先を読まず、観測の関係は端末間の関係で、利用者の連絡先ではない。
- **D5 Search History は申告しない（決定済み）。** アプリは入力されたイベントコードと、近くのイベントのコードのハッシュを operator へ送る（B5）が、照会に答えるだけで、operator の照会処理は問い合わせを書き込まない（`operator/src/event-code-lookup.ts` に書き込みもログ出力も無い）。
- **D6 IP の項目は申告しない（決定済み）。** operator のログが無効なので、IP の項目は作らない。アプリは IP を取らず、operator は IP をメモリ上の rate limit の鍵にだけ使う（O3）。配備先の Cloudflare Worker のログ設定は 2026-12-10 に読み取り専用の Cloudflare API で読み、observability・logs・traces・logpush が無効で tail consumer も無かった（O3。後から有効にできるので、現在の事実であり約束ではない）。確認が 1 つ残る: 公開のブロックチェーン RPC 2 社（B5）が自社のログに残す IP は未確認で、Maintainer が確かめる。結果が申告を変える場合だけ、この項を直す。
- **D8 お試し用の公開イベントの一覧を読む通信（B5、iOS 1.2 から）は申告しない。** Cloudflare の文書を読んだうえでの判断（2026-12-25）で、「記録しない」と明記した文は見つかっていない。この GET はコード、観測、識別子を載せないので、相手に届く利用者の情報は IP アドレスだけになる。levarac.org のドメイン単位の分析では訪問者の IP アドレスが見えるが、`levarac.pages.dev` はその分析に入らない。Cloudflare Pages の文書にも、静的なファイルへのアクセスの記録を持ち主に見せる機能の記載がない。そのため、応答に使った後の IP アドレスを Levarac が集めて持つことはない、と判断した。取得先を levarac.org に変える時、Pages Functions やアクセスの記録を足す時、Cloudflare の文書が変わった時は、判断し直す。
- **D7 主催者が運用する operator への送信を第三者の受信として扱うか。決定済み（2026-12-10、下に記録したコードと配備の事実から）: 1.1 では扱わない。** 1.1 のアプリが観測を送る先は、Levarac が運用する operator だけ。根拠: イベント定義と鍵セットの取得先は Levarac の Worker だけで（`ios/project.yml:196,210`。イベントコードの照会も同じ host、`:214-215`）、その Worker は、受領の鍵が自分のものである定義だけを返す（parallax の `operator/src/d1-event-config.ts:114-116`、`operator/src/workers-entry.ts:527-556`）。送信先はイベント定義の `submissionEndpoint` から決まり（`shared/src/commonMain/kotlin/org/levarac/parallax/registry/EventDefinitionModels.kt:81,141-142`、`ios/Beid/Sensing/ReportSubmissionRuntime.swift:813`）、アプリに operator の許可リストは無い。つまりこの限定は Levarac の Worker の運用で成り立っていて、アプリのコードが保証するものではない。公開ポリシーは、1.1 の送信先が Levarac の運用する operator だけであることと、他者が運用する operator が後で加わりうることを書いている（levarac.org の `privacy.html:60` の最後の文、2026-12-11 公開の `1fb68f884a6275e2d6427d2258a85086c82d4272`）。Tracking は No のまま。

### 診断の扱い

1.1 の Release 設定では診断の共有が無効になっている（`ios/project.yml:206`、`ios/Beid.xcodeproj/project.pbxproj:2061,2316`）。`ios/Beid/App/BeidApp.swift:130–135` は有効な場合にだけ送信処理を作る。過去に共有を許可した端末からも、このビルドは診断レポートを送信しない。

今後、診断の共有を有効にする前に、収集するデータに合わせてマニフェストとこの表を更新し、ストアの回答と公開ポリシーを見直す。

## 公開ポリシーと API の利用理由

- Privacy Policy URL は [アプリ内のリンク](https://levarac.org/privacy)と同じ（`RootView.swift:186`、`AccountSheetView.swift:42`）。Privacy Choices URL はない。
- マニフェストの required-reason API は UserDefaults（CA92.1。`ReportSubmissionRuntime.swift:554`、`AppCoordinator.swift:316`）、system boot time（35F9.1。`AppCoordinator.swift:1355`、`ClockPreflightController.swift:82`）、file timestamp（C617.1）。file timestamp は、旧形式の診断設定を復元する時に予約ファイルの作成日時を読むために使う（`ios/Beid/Support/DiagnosticsQueue.swift:204-214`）。

## 調査対象と限界

2026-12-10 に確認した。

- beid は `release/1.1.0` の `fb164ec4` を基に、今回の初回送信の説明とマニフェストの変更を含めて確認した。配布用のバイナリは別途確認する。
- operator: parallax `main` の `4246631490704067703530045008033436ac0be7`（最初の確認は `48b60b7d353ef5931d83b400aea516d840a36f78`。引用した `operator/`・`verifier-web/`・`protocol/reference/js/src/verification-envelope.ts` はこの 2 つの版で同一なので、行番号は動いていない）。ソースの確認で、配備済みの Worker のコードと D1 の実データは見ていない。配備先 Worker の Cloudflare 側の設定は、2026-12-10 に読み取り専用の Cloudflare API で読んだ内容を O3 に記す。
- 公開ポリシー: levarac.org `main` の `8959379e5e4060a6433caa02a9ff35d149cde97b`（2026-11-26 版）。2026-12-10 に、公開中のページと本文が同じことを確かめた（メールアドレスの難読化だけが違う）。2026-12-11 に PR #12 がマージされ（`f62d3a5ed1323917c65f2bd1861a7651b4e38b43`、本文は PR の先頭 `9b87ac6d5acdc355bf171b8a9618edd992a8bae3` と同一）、公開中のページがこの版になったことを確かめた。同日に PR #13 がマージされ（`1fb68f884a6275e2d6427d2258a85086c82d4272`、Bluetooth の段落 `privacy.html:39,49` だけの変更）、公開中のページに入ったことも確かめた。この版との対応は [privacy-correspondence.md](privacy-correspondence.md) に付け直してある。
- 2026年12月22日に[公開ポリシー](https://levarac.org/privacy)の診断共有と公開台帳の説明を再確認した。実機の通信は捕捉していない。

分類は Apple の [App privacy details](https://developer.apple.com/app-store/app-privacy-details/) と [App Privacy の管理手順](https://developer.apple.com/help/app-store-connect/manage-app-information/manage-app-privacy/) に照らした。仮名だけでは「ユーザーに紐づかない」と言えない。目的・紐づき・トラッキングは別の質問で、公開と広告目的のトラッキングも同じ意味ではない。

## コード上の根拠

B は beid、O は operator、W はウォレット。Play の回答案（Android）もこの番号を参照する。

### B1

**iOS の本番ターゲットは送信 ON。** `ios/project.yml:204` が `BEID_REPORT_SUBMISSION_ENABLED: "YES"`、`:112` が Info.plist のキー。Lab は `NO`（`:311`）。
`ios/Beid/Sensing/ReportSubmissionRuntime.swift:1100-1107` が Info.plist の値を読み、`:543` の `makeIfEnabled` が `SensingCoordinator.swift:1562` から呼ばれる。窓が閉じる時の呼び出しは `SensingCoordinator.swift:5057`（時間窓の境界）、`:5138`（セッション終了）、`:5180`（バックグラウンド移行）で、[#1206](https://github.com/levarac/beid/pull/1206) を含む build では、5 分が終わって 30 秒後のタイマー（`startWindowCloseTimer`）が加わる。どれも `closeWindow`（`:5208`）に入り、`captureAndQueueWindow`（`ReportSubmissionRuntime.swift:578`）へ渡す。
参加時に送信を許可すると、取り消すまで、この端末の全イベントで保存済みの観測と今後の観測を送信できる。「Not now」を選ぶと、観測は端末に残り、その場では送信しない（`RootView.swift:144-159,220`、`ReportSubmissionRuntime.swift:419-428,567-573,895-900`）。
Account で「Send observations」をオフにすると、新たな送信は止まる。送信中の観測は相手に届くことがある（`AccountSheetView.swift:139-145`、`RootView.swift:220`、`ReportSubmissionRuntime.swift:967-975`）。

### B2

*Android の根拠（v1.2 の Play 申告で再検証する。iOS 1.1 の申告には使わない）。2026-09-26 の記述のまま、リンクは固定 commit を指す。*


**Android にも本番の writer と送信処理がある。**
[EventJoinCoordinator.kt:143–153](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/src/main/kotlin/org/levarac/beid/sensing/EventJoinCoordinator.kt#L143-L153)
が app の保存領域を渡し、[同:276–286](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/src/main/kotlin/org/levarac/beid/sensing/EventJoinCoordinator.kt#L276-L286)
が runtime を取得する。
[WindowObservationAccumulator.kt:155–199](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/src/main/kotlin/org/levarac/beid/sensing/WindowObservationAccumulator.kt#L155-L199)
で保存と drain を接続し、窓が閉じると自動で drain する。
[WindowObservationSubmissionDrain.kt:240–244](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/src/main/kotlin/org/levarac/beid/sensing/WindowObservationSubmissionDrain.kt#L240-L244)
が lookup または POST を実行する。

**両 OS の実入力。**
[ReportSubmissionRuntime.swift:308–324](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/ios/Beid/Sensing/ReportSubmissionRuntime.swift#L308-L324)
と [WindowObservationAccumulator.kt:473–483](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/src/main/kotlin/org/levarac/beid/sensing/WindowObservationAccumulator.kt#L473-L483)
はイベント署名鍵、event ID、時刻、自己／周辺 RPID、参加コミットメントを shared に渡す。
iOS は rpidClaimHex を nil、Android は factory の null default
（[MutualSensingObservation.kt:143](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/shared/src/commonMain/kotlin/org/levarac/parallax/observation/MutualSensingObservation.kt#L143)）を使う。

### B3

**送信本文は集計の件数ではない。** 署名する観測の本文は `MutualSensingObservation.kt:52-58`（payload）、`:73-82`（ObservationV1）、`:95-101`（COSE の保護ヘッダ）で組み立てる。

| 部分 | 実際の値 | 申告上の意味 |
| --- | --- | --- |
| Observation | version、窓の UUID、profile、event ID（context）、イベントごとの署名公開鍵（observer）、秒単位の時刻（observedAt）、自分の回転 ID（subject） | イベントへの参加、時間、仮名の参加者識別 |
| payload | イベント定義の digest、ENIN（5 分の時間窓の番号）、観測した回転 ID の完全な集合、null の rpidClaim、参加コミットメント | 周辺の端末との近接関係。件数だけには集約しない |
| COSE ヘッダと署名 | アルゴリズム、content type、公開鍵由来の kid、署名 | 検証とイベント内の結びつけ |

入力は `ReportSubmissionRuntime.swift:759-778`。rpidClaim は常に nil（`:775`）。参加コミットメントは `SHA-256(イベント署名鍵 ‖ owner 鍵 ‖ 乱数 16 バイト)`（`ios/Beid/Sensing/EventCommitment.swift:19-21`、乱数は `SensingCoordinator.swift:4677`）で、セッションごとに作り直す。
observedAt は窓を閉じた瞬間の端末時計の秒（`ReportSubmissionRuntime.swift:628`）で、最後の窓では、#1206 より前の build ではセッションを終えた時刻か、アプリが背面へ移った時刻に近い。#1206 を含む build ではふつう、5 分が終わって約 30 秒後か、それより前にセッションを終えた時刻、またはアプリが背面へ移った時刻になる。
観測本文に、名前・メール・電話・GPS 座標・広告 ID・ウォレットアドレス・owner 公開鍵の欄は無い。ただしこれは**本文だけ**の否定で、IP（O3）の否定ではない。
RPID は端末同士が交換する仮名で、アドレス帳を読むものではない。署名は暗号化ではなく、operator も公開の読み取り（O2）も本文を読める。

### B4

**観測の送信と receipt の確認は HTTPS。** `shared/src/commonMain/kotlin/org/levarac/parallax/submission/SubmissionClient.kt:64-84` が署名済みのバイト列を POST し、`:86-96` が観測の digest で receipt を GET する。`SubmissionModels.kt:234-245` が本番の endpoint に HTTPS を要求する（HTTP は明示的に有効にした loopback の試験だけ）。送信先は検証済みのイベント定義が決める（`ReportSubmissionRuntime.swift:96-101`）。

### B5

**観測以外の通信が 6 つある。** 最後の 1 つは iOS 1.2 から。

- イベントコードの入力: コードそのものを operator へ GET する（`ios/Beid/Navigation/AppCoordinator.swift:1045`、URL は `ios/project.yml:214`）。
- 近くのイベントの検出: コードのハッシュを GET する（`ios/Beid/Sensing/SensingCoordinator.swift:4432`、`ios/project.yml:215`）。
- イベント定義と鍵集合の取得: operator の公開 artifact（`ios/project.yml:196,210`）。
- イベントの照合: ブロックチェーンの読み取り RPC を、第三者の公開 RPC 2 社（`ethereum-sepolia-rpc.publicnode.com`、`public.1rpc.io`）へ送る。呼び出しは `getEventForClient(eventId)`（`shared/src/commonMain/kotlin/org/levarac/parallax/registry/RegistryClient.kt:393-398`、`.../registry/JsonRpcEthCallAdapter.kt:63-65`）。Etherscan（`api.etherscan.io`）は API キーが空（`ios/project.yml:183`）で、このリポジトリに注入する処理も無いため、出荷ビルドでは使わない。
- 時計の確認: operator の origin へ HEAD を送り、`Date` ヘッダだけを読む（`ios/Beid/Sensing/ClockPreflightController.swift:38-46`、origin は `AppCoordinator.swift:488-493`）。
- お試し用の公開イベントの一覧（iOS 1.2 から）: コード入力の画面を Now か Sensing の画面から開いた時に、`https://levarac.pages.dev/beid-test-events.json` を 1 回 GET する（`shared/src/commonMain/kotlin/org/levarac/beid/shared/event/SuggestedEventsFetcher.kt`、呼び出しは `ios/Beid/Views/EventCodeEntryView.swift` の `EventCodeSuggestion`）。起動した時と最初の案内の間は送らない。イベントコード、観測、識別子は載せず、`User-Agent` は `beid`、`Accept-Language` は `*` に固定する。申告しない理由は D8。

受信側には IP アドレスなどが見える。保持・二次利用は D5・D6。

### O1

**operator は受理した観測と receipt を保持し、削除の手段を持たない。** parallax `operator/src/operator-store.ts:3-10`（`signedObservation`、`acceptanceReceipt`）、`operator/migrations/0001_initial.sql:6-12`（`observations` テーブル）。HTTP の route に DELETE が無い（`operator/src/http-handler.ts` の route は `:648-905` の GET と `:742` の POST だけ）。`/health` は retention を `indefinite` と返す（`:660`）。観測を一時処理や短期の自動削除とは申告できない。これはソースの確認で、稼働中の `/health` の読み取りではない。

### O2

**operator へ送った観測は公開の読み取り経路でそのまま出る。** `operator/src/http-handler.ts:920-924` の `isPublicOperatorRead` が `/health`、`/artifacts/*`、`/v1/*`（POST の `/v1/observations` を除く）を公開の読み取りとし、`:626-636` が CORS を `*` にする。`:865-903` の `/v1/events/:context/verification` は署名済みの観測のバイト列（`signedObservation`）を返す。利用者の認証は無い。形は `operator/docs/verification-envelope.md`。
検証用の経路が返すのは anchor 済みの範囲に限る（同文書）。封印済みの束は、検証できない時も別の経路からダウンロードできる（対応表の P1 と P3）。受理した観測がすべて今すぐ公開されるとは限らない。
ブラウザの検証ページ（`operator/src/workers-entry.ts:565-566`、ソースは `verifier-web/src/main.ts:11-27`）は、再計算した関係の数（`tally.count`）と関係の一覧を出す。最小人数の制限は parallax のコードに無い。

### O3

**IP を扱うコードがあり、削除を約束する証拠は無い。** `operator/src/workers-entry.ts:581` が `cf-connecting-ip` を rate limit に渡す。rate limit の状態は `operator/src/http-handler.ts:601-602,750` のメモリ上の Map で、D1 の表に入るのは観測と receipt だけ（`operator/migrations/0001_initial.sql:6-11`）。`operator/wrangler.jsonc` にログや observability の設定は無い。配備済みの Worker `parallax-observation-operator` は、2026-12-10 に読み取り専用の Cloudflare API で読んだ時点で、observability・logs・traces・logpush がすべて無効で、tail consumer も無い。設定は後から有効にできるので、現在の事実であり、約束ではない。利用者のデータを削除する操作は無く、O1 のとおり保持は無期限。RPC 2 社のログの保持、バックアップは読んでいない。窓口での手作業の対応は未確認。

### W1

**v1.1 の iOS にウォレット接続の画面は無い。** `AccountSheetView.swift:18` が「H1 は v1.1 でウォレットの行をすべて外す」と書き、`ios/Beid/Navigation/AppCoordinator.swift:839-840,847` が「v1.1 にウォレット接続の手順・UI は無い」と書く。接続・署名を呼ぶ画面側の呼び出しは無い（`git grep` で `connectWalletFromAccountSheet`・`completeWalletConnect` の呼び出しはテストと定義だけ）。ストアの説明も「ウォレットは接続しない」（`docs/app-store/version/1.1/en-US.json`）。
MetaMask SDK 0.8.10 はまだリンクしている（`ios/Beid.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved:14-19`、`ios/project.yml:19-32`）。URL を受けて渡す処理（`ios/Beid/App/BeidApp.swift:59-60`）と切断の処理（`AppCoordinator.swift:1323-1329`）が残る。SDK の初期化は `enableDebug: false` で、SDK の解析送信を止める（`ios/Beid/Onboarding/MetaMaskConnector.swift:341-347`。MetaMask SDK `Analytics.swift:30-37` は debug が false なら送らない）。
ウォレットのアドレスは観測の本文に載らず（B3）、v1.1 の画面からは取得もされない。

### W2

*Android の根拠（上と同じ扱い）。*


**更新（2026-09-26）:** main `77efbf61`（PR [#695](https://github.com/levarac/beid/pull/695)、Issue [#693](https://github.com/levarac/beid/issues/693) を close）で、Android も SDK 構築直後に `enableDebug(false)` を呼ぶようになった。
独立 checker は次を確認している。
- `Analytics.trackEvent` は唯一の HTTPS 送信経路で、`Analytics.kt:35` の `if (!enableDebug) return` によって送信前に戻る。
- 最初の送信より前にこのフラグが立つ。
- 修正を外すとテストが RED になる。

以下は修正**前**の build（`45c39e69` 以前から作った Android build）の記述で、それらの build が配布に残っている間は有効である。

**修正前の Android は同じ analytics 無効化をしていない。**
[android/app/build.gradle.kts:134](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/build.gradle.kts#L134)
の SDK 0.6.6 と
[WalletConnector.kt:79–101](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/src/main/kotlin/org/levarac/beid/sensing/WalletConnector.kt#L79-L101)
を確認した。SDK tag 0.6.6 の commit は `a448378fbedc3afbf70759ba71294f7819af2f37`。
[Ethereum.kt:54–58](https://github.com/MetaMask/metamask-android-sdk/blob/a448378fbedc3afbf70759ba71294f7819af2f37/metamask-android-sdk/src/main/java/io/metamask/androidsdk/Ethereum.kt#L54-L58)
の enableDebug は true が既定値。
[CommunicationClientModule.kt:22–23](https://github.com/MetaMask/metamask-android-sdk/blob/a448378fbedc3afbf70759ba71294f7819af2f37/metamask-android-sdk/src/main/java/io/metamask/androidsdk/CommunicationClientModule.kt#L22-L23)
も既定の Analytics() を構築する。
[Analytics.kt:23–38](https://github.com/MetaMask/metamask-android-sdk/blob/a448378fbedc3afbf70759ba71294f7819af2f37/metamask-android-sdk/src/main/java/io/metamask/androidsdk/Analytics.kt#L23-L38)
は HTTPS の MetaMask analytics endpoint に送る。
[CommunicationClient.kt:109–124](https://github.com/MetaMask/metamask-android-sdk/blob/a448378fbedc3afbf70759ba71294f7819af2f37/metamask-android-sdk/src/main/java/io/metamask/androidsdk/CommunicationClient.kt#L109-L124)
に session／channel ID、時刻、SDK version、platform、app metadata／package ID があり、
[Ethereum.kt:296–310](https://github.com/MetaMask/metamask-android-sdk/blob/a448378fbedc3afbf70759ba71294f7819af2f37/metamask-android-sdk/src/main/java/io/metamask/androidsdk/Ethereum.kt#L296-L310)
と [同:374–382](https://github.com/MetaMask/metamask-android-sdk/blob/a448378fbedc3afbf70759ba71294f7819af2f37/metamask-android-sdk/src/main/java/io/metamask/androidsdk/Ethereum.kt#L374-L382)
が接続結果／RPC method のイベントを発火する。
広告 ID やウォレット残高の送信を確認したわけではない。source による経路の確認であり、
端末からの実送信や受信先の保持期間は未測定。

### W3

*Android の根拠（上と同じ扱い）。*


**ウォレットアドレスと owner 公開鍵は観測本文の外の署名要求に入る。**
[iOS SensingCoordinator.swift:3403–3414](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/ios/Beid/Sensing/SensingCoordinator.swift#L3403-L3414)
と [Android EventJoinCoordinator.kt:1062–1078](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/src/main/kotlin/org/levarac/beid/sensing/EventJoinCoordinator.kt#L1062-L1078)
は wallet address、owner public key、chain ID、nonce、issuedAt を使って binding message を作る。
Android の実呼出しは
[WalletConnector.kt:323–353](https://github.com/levarac/beid/blob/45c39e698722883e930b36f45a3955929f601048/android/app/src/main/kotlin/org/levarac/beid/sensing/WalletConnector.kt#L323-L353)、iOS は W1。
端末内の表示用キャッシュがあることから「ウォレット情報は端末外へ一切出ない」と一般化しない。
SDK／ウォレットの relay、保持、暗号化、利用者の操作による共有例外の適用は U3。
