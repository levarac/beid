# App Review notes (en-US)

これは `asc review details-create --notes` に入れる本文の正本。
**書いてあるとおりに動かないと落ちるので、ビルドの挙動が変わったらこのファイルも同じ PR で変える。**

## 現行ビルドで書ける版（NOW）

下の本文は、**提出する Release ビルドで審査員が実際にできることだけ**を書いている。
デモ経路（`useDemoEventMode`）は Release ビルドで常に無効なので、
「コードを入れるとデモが動きます」とは書けない。書けば嘘になり、審査員はその場で詰まる。

> ### What beid does
>
> Nearby phones running beid exchange identifiers over Bluetooth Low Energy: one that rotates
> every five minutes and a short one that stays the same for the event. Any Bluetooth device in
> range can read them while beid is sensing at an event. Each phone can keep a local Record of the
> devices it detected during an event.
>
> ### What the app can detect
>
> A single phone stays on the sensing screen when it has no nearby peers. A phone starts
> recording as soon as it detects one other phone using the same event code. Two phones
> in total are enough. A local Record describes what that phone detected. A public mutual
> relation requires accepted observations in both directions in the same event, definition
> and time window. These observations identify devices and do not establish who attended.
>
> <VIDEO — 添付してからこの段落を使う。動画がまだ無いなら、この段落ごと削る。>
> The attached video shows two nearby phones joining the event and detecting each other.
>
> ### What you can verify on one device
>
> 1. Launch the app. No account, no sign-up, and no wallet is required to proceed.
> 2. Onboarding asks for Bluetooth permission. Grant it.
> 3. On the Now tab, beid listens for nearby events over Bluetooth. With no venue nearby it reads
>    "Listening." and, after about 30 seconds, "Not found yet." with an "Enter event code" button.
>    Nothing is joined or recorded at this point.
> 4. Tap "Enter event code", enter the code below and tap "Join event". If asked about sending
>    observations, choose "Not now" to join without uploading. The app checks the event against a public
>    registry before joining, so this also demonstrates the network and verification path. It then
>    shows the "Sensing" screen ("Listening for nearby devices…") and, with no other beid device
>    nearby, stays there, the expected result described above. It will still not produce a record
>    without a nearby peer.
>
> Event code: **<CODE>** (valid through <DATE>; contact us if it has lapsed and we will reissue)
>
> ### Bluetooth background modes
>
> The app declares `bluetooth-central` and `bluetooth-peripheral` background modes. Both are
> essential: the app must keep observing and keep being observable for the duration of an event,
> which routinely runs for hours while the phone is in a pocket. If the app stopped when
> backgrounded, it would record nothing, which is its only function.
>
> ### Data
>
> With permission, beid sends saved and future signed observations across events to each
> event’s operator. Turn off Send observations in Account to stop new uploads. Publication
> can be delayed. Accepted observations are kept and become downloadable by anyone once
> published through the public verification API. Each includes
> a per-event signing public key, the phone’s rotating Bluetooth ID and those it heard, the
> event ID, time, five-minute window number, definition digest and a session’s salted
> commitment. They omit names, accounts, contact details, hardware and advertising IDs,
> wallet addresses and coordinates. They are not used for tracking or advertising.
>
> Sharing diagnostics is optional and off by default. When available, the join prompt and
> Account offer Share diagnostics. When on, beid requests an hourly key from
> Levarac and uploads a random diagnostic ID, temporary names for its own Bluetooth IDs
> with validity periods and for nearby IDs, event and Bluetooth activity, timing, signal
> strength, device model, OS version and app build. Levarac can match names to IDs it receives.
> Nearby IDs include those of devices with sharing off. Turning sharing off clears pending
> reports on this device. Levarac schedules report deletion 90 days after receipt.
>
> The Levarac operator looks up event codes or hashes, returns public event definitions and
> answers HEAD requests for clock checks. PublicNode and 1RPC receive the event ID and IP
> address for Sepolia registration lookups. In Organizer tools, scanning or pasting a venue
> link downloads the pack over HTTPS and exposes the IP address to that host.
>
> ### Contact
>
> <CONTACT NAME>, <CONTACT EMAIL>, <CONTACT PHONE>. We can arrange a live two-device demonstration
> over video call at your convenience.

## dispatch#61 が実装された後の版（LATER — まだ使わない）

dispatch#61 で「Release ビルドにレビュー済みの審査用ウォークスルーを入れる」が完了したら、
上の「What you can verify on one device」を次で差し替える。**#61 がマージされるまでこのブロックは使わない。**

> ### What you can verify on one device
>
> 1. Launch the app and grant Bluetooth permission.
> 2. <#61 が定めた入口の操作をここに書く>
> 3. The app runs a scripted walkthrough of the full flow — joining, sensing, a record being
>    produced, and the record's detail — with no second device and no venue equipment.
> 4. Records produced this way are marked as demonstration records and are visibly distinguished
>    from records produced by real sensing.

## 埋めるべき穴

| 穴 | 誰が | 状態 |
| --- | --- | --- |
| `<CODE>` — 審査員に渡すイベントコード | ops-event | **今あるイベントは使えない**（下記）。載せるなら審査専用イベントを登録する |
| `<DATE>` — そのコードの有効期限 | ops-event | 審査専用イベントの定義の窓の終わり。審査期間より十分先にする |
| `<CONTACT NAME/EMAIL/PHONE>` | Ken | 審査情報の必須項目。推測で埋めない |
| 2 台間のデモ動画 | Ken / devices seat | `asc review attachments-upload` で添付できる |

## 注意

- **イベントコードの有効期限が審査中に切れるのが、この経路の一番ありそうな失敗**。
  `DefinitionSelection.kt` は `validFrom <= now <= validUntil` で切るだけなので、
  窓を出た瞬間にコードが通らなくなる。審査は数日〜数週間開くことがある。
- 審査ノートに「デモモードがあります」と書かない。Release ビルドには無い。
- **既存のイベントはどれもコードに使えない**（ops-event, 2026-09-17 19:2x JST に確認）。
  `parallax-demo` は無効化済み（`acceptanceEnabled false`）。受付中の `parallax-sepolia-20260917-05` は
  定義の窓が 2026-09-19T00:25Z で終わる。定義の窓には上限が無いので、審査専用に長い窓のイベントを登録すれば
  コード入力から参加までは審査期間中も通る。
- **会場のリンクや QR は審査ノートに載せない。** 会場が配る envelope には端末側で強制される 60 分のリースがあり、
  再署名のたびにリンクが無効になる。数日開く審査の間に必ず切れる。
- 手順 4 は「参加できる」ことしか示さない。観測相手がいないので記録は生まれない。ノートの文面もそう書いてある。
