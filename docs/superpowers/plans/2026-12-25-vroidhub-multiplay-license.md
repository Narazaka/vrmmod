# VRoid Hub マルチプレイ用ライセンス対応 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** VRoid Hub のモデルを、マルチプレイ用ライセンスで他のプレイヤーにも表示する。見る側はログイン不要で、専用サーバーでも動く。

**Architecture:** 「誰に何を送るか」「いつ発行するか」「誰のモデルを読み込むか」の3つの判断を、Minecraft に依存しないクラス（`SharedModelRegistry` / `ModelShareState` / `OtherPlayerModelTracker`）に置き、単体テストで固める。Minecraft・HTTP に触る側は、1秒ごとにその判断を呼び出して結果を実行するだけにする。

**Tech Stack:** Kotlin 2.1、Architectury API 15.0.3 / 13.0.8 / 9.2.14、Stonecutter 0.8 + Stonecraft 1.9、java.net.http、Gson、JUnit 5（HTTP の模擬は JDK 付属の `com.sun.net.httpserver.HttpServer`）

**Spec:** `docs/superpowers/specs/2026-12-25-vroidhub-multiplay-license-design.md`（以下「設計書」。各タスクの実装者も読むこと）

## Global Constraints

- 対象は6バリアント: `1.21.4-fabric` `1.21.4-neoforge` `1.21.1-fabric` `1.21.1-neoforge` `1.20.1-fabric` `1.20.1-forge`。版の差は Stonecutter の条件（`//? if HAS_CUSTOM_PAYLOAD {` など）で書く。`stonecutter active "1.21.4-fabric"` は変えない
- 認証情報（client_id、client_secret、トークン、ライセンス ID の実値）を、コード・テスト・文書・コミットメッセージに書かない。テストの ID は架空の値にする
- 根拠にするのは公開ドキュメントと設計書の実測値だけとする
- `mod.version` の変更、CHANGELOG、リリースはこの作業に含めない
- 取得した VRM をディスクに書かない
- 通信とファイル読み書きは `net.minecraft.Util.ioPool()` で行い、状態の変更は `Minecraft.getInstance().execute { }` でクライアントスレッドに戻してから行う
- 定数: 429 の停止 5分／再試行 60秒／同じ人の取得間隔 30秒／期限の1時間前に再発行／同時取得 2件／ID は64文字まで／スケール 0.05〜10
- コメントは既存の量に合わせる。変更の経緯や没案は書かない
- コミットは1行（`feat: ...` / `fix: ...` / `docs: ...`）。本文もトレーラーも付けない。`git add` はファイル名を指定する（`git add -A` と `git add .` は使わない）

## Review Focus

設計書が直接は触れていないが、実際に起きると困る入力。対応するテストを各タスクに入れてある。

1. 端末の時計が大きくずれている → 発行した瞬間に期限切れと判定し、毎秒再発行してはならない（Task 7）
2. 自分の設定を保存しただけ → 読み込み直しの間に共有が解除され、相手側のモデルが消えてはならない（Task 7）
3. 共有と解除を交互に送り続ける相手がいる → 解除をはさんでも30秒の間隔が守られる（Task 8）
4. 取得中にライセンスが更新され、古いライセンスの 404 があとから届く → 失敗扱いで止まらず、新しいライセンスで取り直す（Task 8）
5. ダウンロードが途中で止まったまま終わらない → 打ち切って、同時取得の枠を空ける（Task 3）

## 作業環境

- **まっさらな checkout で作業する。** 所有者の手元の作業フォルダには、未コミットの調査用ログが3ファイル（`LivingEntityRendererMixin.java`、`VrmFirstPersonRenderer.kt`、`VrmRenderer.kt`）にあり、1.20.1 のコンパイルが通らない。この3ファイルは今回の変更対象ではない
- ブランチ名は `feature/vroidhub-multiplay-license`
- JDK 21 で Gradle を起動し、JDK 17 も入れておく。自動検出されない場合は `-Porg.gradle.java.installations.paths=<JDK17>,<JDK21>` を付ける
- 認証情報がなくてもビルドとテストは通る。計画を書いた時点では、1.21.4-fabric、1.21.1-neoforge、1.20.1-fabric、1.20.1-forge の各106件がすべて成功している

よく使うコマンド:

```bash
./gradlew :1.21.4-fabric:test --tests "net.narazaka.vrmmod.network.*"   # 開発中
./gradlew :1.21.4-fabric:test :1.21.1-neoforge:test :1.20.1-fabric:test :1.20.1-forge:test --continue
./gradlew chiseledBuild -x test                                        # 全バリアント
```

## ファイル構成

| ファイル | 役割 |
|---|---|
| `network/SharedModel.kt`（新規） | 共有するモデルの情報、読み書き、検証 |
| `network/ModelAnnouncePayload.kt` `network/PlayerModelPayload.kt` | v2 の通信形式 |
| `network/SharedModelRegistry.kt`（新規） | サーバーの記録と、誰に何を送るかの判断 |
| `network/VrmModServer.kt` | 判断の結果を送信する |
| `network/VrmModNetwork.kt` | 両側で使う登録と、サーバーからの送信 |
| `network/VrmModClientNetwork.kt`（新規） | クライアントだけで使う登録と送信 |
| `network/OtherPlayerModelTracker.kt`（新規） | 誰を取得し、誰を破棄するかの判断 |
| `network/MultiplayModelHandler.kt` | 判断に従って取得・表示する |
| `vroidhub/VRoidHubApi.kt` | HTTP、エラーの分類、容量制限、429 の停止 |
| `vroidhub/VRoidHubAuth.kt` | スコープ、トークンの更新 |
| `vroidhub/VRoidHubSelection.kt`（新規） | 利用許可の判定と、選んだモデルの記録 |
| `vroidhub/VRoidHubModelCache.kt` | モデル一覧のキャッシュだけにする |
| `client/OwnVRoidHubModel.kt`（新規） | 自分のモデルの取得・保持・再試行 |
| `client/ModelShareState.kt`（新規） | いつ発行し、何を通知するかの判断 |
| `client/ModelSharing.kt`（新規） | 判断に従って発行・通知する |
| `client/VrmModClient.kt` `client/VrmModScreen.kt` `client/VrmModConfig.kt` | 初期化、画面、設定 |
| `platform/VrmModFabricClient.kt` `VrmModNeoForgeClient.kt` `VrmModForgeClient.kt`（新規） | クライアント専用の入口 |

パスは `src/main/kotlin/net/narazaka/vrmmod/` から、テストは `src/test/kotlin/net/narazaka/vrmmod/` からの相対とする。

---

### Task 1: 専用サーバーで動く入口

**Files:**
- Modify: `VrmMod.kt`、`network/VrmModNetwork.kt`、`client/VrmModClient.kt`、`platform/VrmModFabric.kt`、`platform/VrmModNeoForge.kt`、`platform/VrmModForge.kt`
- Create: `network/VrmModClientNetwork.kt`、`platform/VrmModFabricClient.kt`、`platform/VrmModNeoForgeClient.kt`、`platform/VrmModForgeClient.kt`
- Modify: `src/main/resources/fabric.mod.json`、`src/main/resources/META-INF/mods.toml`、`src/main/resources/META-INF/neoforge.mods.toml`、`build.gradle.kts`

**Interfaces:**
- Produces: `VrmModNetwork.register()`（両側）、`VrmModClientNetwork.register()`（クライアントのみ）

- [ ] **Step 1: 今は専用サーバーで動かないことを確認する**

  開発用のテストサーバーを使う。専用サーバーと同じ側で MOD を初期化し、EULA への同意は要らない。

  Run: `./gradlew :1.20.1-forge:runGameTestServer :1.21.4-fabric:runGameTestServer --continue`
  Expected: Forge は `Failed to create mod instance. ModID: vrmmod` と `NoSuchMethodError: ... registerS2CReceiver` で止まる。Fabric は `Registering VRM mod network packets` が一度も出ない

- [ ] **Step 2: 受信の登録を分ける**

  `VrmModNetwork.register()` は C2S の受信だけを登録する。1.21.x では、`Platform.getEnvironment() == Env.SERVER` のときだけ `NetworkManager.registerS2CPayloadType(PlayerModelPayload.TYPE, PlayerModelPayload.CODEC)` も呼ぶ（クライアントでは S2C の `registerReceiver` が型も登録し、二重登録は例外になる）。S2C の受信は `VrmModClientNetwork.register()` に移し、`VrmModClient.init()` の先頭から呼ぶ。

- [ ] **Step 3: 入口クラスを分ける**

  - `VrmModFabric` は `ModInitializer` にして `VrmMod.init()` だけを呼ぶ。`VrmModFabricClient : ClientModInitializer` は `VrmModClient.init()` と `WorldRenderEvents` の登録を持つ。`fabric.mod.json` の `main` に前者、`client` に後者を書く
  - `VrmModNeoForge` / `VrmModForge` は `VrmMod.init()` を呼び、`FMLEnvironment.dist.isClient` のときだけ `VrmModNeoForgeClient.init(container)` / `VrmModForgeClient.init()` を呼ぶ。設定画面と `RenderLevelStageEvent` の登録はこの `object` に移す

- [ ] **Step 4: サーバー停止時に記録を消す**

  `VrmMod.init()` に `LifecycleEvent.SERVER_STOPPED.register { VrmModServer.clear() }` を足す。シングルプレイでは、同じプロセスで次のワールドが開かれるため。

- [ ] **Step 5: 依存の `side` を直す**

  `mods.toml` と `neoforge.mods.toml` の `side = "CLIENT"` を、6か所とも `side = "BOTH"` にする。

- [ ] **Step 6: `client2` の実行フォルダを分ける**

  `build.gradle.kts` の `loom.runConfigs.create("client2") { ... }` に足す:

  ```kotlin
  runDir = rootProject.file("run/${stonecutter.current.version}-$loader-client2").relativeTo(projectDir).path
  ```

- [ ] **Step 7: 共通側がクライアント専用クラスを参照しないことを確認する**

  Run: `grep -nE "net\.minecraft\.client|vrmmod\.(client|render)\.|VrmModClientNetwork|MultiplayModelHandler" src/main/kotlin/net/narazaka/vrmmod/VrmMod.kt src/main/kotlin/net/narazaka/vrmmod/network/VrmModNetwork.kt src/main/kotlin/net/narazaka/vrmmod/network/VrmModServer.kt`
  Expected: 出力なし

- [ ] **Step 8: 全バリアントをビルドする**

  Run: `./gradlew chiseledBuild -x test`
  Expected: `BUILD SUCCESSFUL`

- [ ] **Step 9: 専用サーバー側で初期化できることを確認する**

  Run: `./gradlew :1.20.1-forge:runGameTestServer :1.21.4-fabric:runGameTestServer :1.21.1-neoforge:runGameTestServer --continue`
  Expected: 3つとも `Registering VRM mod network packets` が出て、`Failed to create mod instance` と `NoSuchMethodError` が出ない。テストを1つも登録していないため、最後は `No test functions were given!` で終わる。Gradle の成否はローダーによって違う（Fabric は失敗、NeoForge は成功を返す）ので、ログで判断する

- [ ] **Step 10: Commit** — `feat: support dedicated servers`

---

### Task 2: 通信形式 v2 とサーバーの配布

**Files:**
- Create: `network/SharedModel.kt`、`network/SharedModelRegistry.kt`
- Modify: `network/ModelAnnouncePayload.kt`、`network/PlayerModelPayload.kt`、`network/VrmModServer.kt`、`network/VrmModNetwork.kt`、`network/VrmModClientNetwork.kt`、`network/MultiplayModelHandler.kt`、`client/VrmModClient.kt`（`announceModel`）、`vroidhub/VRoidHubModels.kt`
- Test: `network/SharedModelTest.kt`、`network/SharedModelRegistryTest.kt`

**Interfaces:**
- Produces:

  ```kotlin
  data class SharedModel(val modelId: String, val versionId: String, val licenseId: String,
                         val scale: Float, val normalMode: NormalMode, val isR18: Boolean) {
      fun isValid(): Boolean
      companion object {
          const val MIN_SCALE = 0.05f
          const val MAX_SCALE = 10f
          fun write(buf: FriendlyByteBuf, model: SharedModel?)
          fun read(buf: FriendlyByteBuf): SharedModel?
      }
  }
  data class ModelAnnouncePayload(val model: SharedModel?)
  data class PlayerModelPayload(val playerUUID: UUID, val model: SharedModel?)

  class SharedModelRegistry {
      data class Delivery(val to: UUID, val subject: UUID, val model: SharedModel?)
      fun announce(player: UUID, model: SharedModel?): List<Delivery>
      fun quit(player: UUID): List<Delivery>
      fun clear()
  }

  VrmModNetwork.sendToPlayer(player: ServerPlayer, payload: PlayerModelPayload)
  VrmModClientNetwork.send(model: SharedModel?)
  VrmModClientNetwork.canServerReceive(): Boolean
  ```

- `DownloadLicense` に `character_model_version_id: String = ""` と `expires_at: String = ""` を、この順で末尾に足す

- [ ] **Step 1: 失敗するテストを書く**

  ```kotlin
  class SharedModelTest {
      private val model = SharedModel("100", "200", "300-400", 0.9f, NormalMode.ON, isR18 = true)
      private fun roundTrip(m: SharedModel?): SharedModel? {
          val buf = FriendlyByteBuf(Unpooled.buffer())
          SharedModel.write(buf, m)
          return SharedModel.read(buf).also { assertEquals(0, buf.readableBytes()) }
      }

      @Test fun `round trip`() { assertEquals(model, roundTrip(model)); assertNull(roundTrip(null)) }

      @Test fun `too long id is rejected while decoding`() {
          assertThrows(DecoderException::class.java) { roundTrip(model.copy(licenseId = "1".repeat(65))) }
      }

      @Test fun `valid values`() {
          for (m in listOf(model, model.copy(scale = 0.05f), model.copy(scale = 10f), model.copy(licenseId = "a_B-9".padEnd(64, '0'))))
              assertTrue(m.isValid(), "$m")
      }

      @Test fun `invalid values`() {
          for (id in listOf("", "../x", "a/b", "a?b", "a b", "あ", "1".repeat(65))) {
              assertFalse(model.copy(modelId = id).isValid(), id)
              assertFalse(model.copy(versionId = id).isValid(), id)
              assertFalse(model.copy(licenseId = id).isValid(), id)
          }
          for (s in listOf(0f, 0.049f, 10.1f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) assertFalse(model.copy(scale = s).isValid(), "$s")
      }
  }

  class SharedModelRegistryTest {
      private val a = UUID(0, 1); private val b = UUID(0, 2); private val c = UUID(0, 3)
      private val model = SharedModel("1", "1", "L1", 1f, NormalMode.AUTO, false)
      private val registry = SharedModelRegistry()

      @Test fun `newcomer without a model still receives existing models`() {
          registry.announce(a, null); registry.announce(a, model); registry.announce(b, null)
          assertEquals(listOf(Delivery(c, a, model)), registry.announce(c, null))
      }

      @Test fun `changes go only to players who announced`() {
          registry.announce(a, null); registry.announce(b, null)
          assertEquals(listOf(Delivery(b, a, model)), registry.announce(a, model))
          assertEquals(listOf(Delivery(b, a, null)), registry.announce(a, null))
      }

      @Test fun `same announcement is not delivered again`() {
          registry.announce(a, null); registry.announce(b, null); registry.announce(a, model)
          assertEquals(emptyList<Delivery>(), registry.announce(a, model))
      }

      @Test fun `invalid model is treated as none`() {
          registry.announce(a, null); registry.announce(b, null); registry.announce(a, model)
          assertEquals(listOf(Delivery(b, a, null)), registry.announce(a, model.copy(licenseId = "../x")))
      }

      @Test fun `quit clears the model for others`() {
          registry.announce(a, model); registry.announce(b, null)
          assertEquals(listOf(Delivery(b, a, null)), registry.quit(a))
          assertEquals(emptyList<Delivery>(), registry.quit(c))
      }

      @Test fun `clear makes the next announcement the first one`() {
          registry.announce(a, model); registry.announce(b, null); registry.clear()
          registry.announce(a, model)
          assertEquals(listOf(Delivery(b, a, model)), registry.announce(b, null))
      }
  }
  ```

- [ ] **Step 2: テストが失敗することを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "net.narazaka.vrmmod.network.*"`
  Expected: コンパイルエラー（`SharedModel` が未定義）

- [ ] **Step 3: `SharedModel` を実装する**

  並びは `boolean 有無 → modelId → versionId → licenseId → float scale → byte normalMode.ordinal → boolean isR18`。文字列は `readUtf(64)` で読む。`normalMode` の範囲外は、既存と同じく `coerceIn` で丸める。`RegistryFriendlyByteBuf` は `FriendlyByteBuf` の子なので、読み書きに版の分岐は要らない。ID は `[A-Za-z0-9_-]{1,64}` で検証する。

- [ ] **Step 4: 通信の型を v2 にする**

  `ResourceLocation` のパスを `model_announce_v2` / `player_model_v2` にする。旧 ID は登録しない。`CODEC` と 1.20.1 用の `encode` / `decode` は `SharedModel.write` / `read` を呼ぶだけにする。

- [ ] **Step 5: `SharedModelRegistry` を実装し、`VrmModServer` を置き換える**

  中身は `HashMap<UUID, SharedModel?>`（値の `null` は「共有モデルなし」）。`announce` は、不正な値を `null` に直し、前回と変わったときだけ他の記録済みプレイヤーへの配布を作り、最初の通知なら既存の共有モデルを本人への配布に加える。`VrmModServer` は `Delivery.to` を `playerList.getPlayer` で引き、いなければ飛ばす。呼び出しはすべてサーバースレッドで行われる。

- [ ] **Step 6: クライアント側を新しい型に合わせる**

  `announceModel` は、ライセンスを取れたときだけ `SharedModel` を送り、取れなければ `null` を送る（`isR18` は `true` 固定。Task 7 で置き換える）。`MultiplayModelHandler` は `payload.model` を使い、自分の権限で通常ライセンスを発行する代替経路を消す。

- [ ] **Step 7: テストが通ることを確認する**

  Run: `./gradlew :1.21.4-fabric:test :1.21.1-neoforge:test :1.20.1-fabric:test :1.20.1-forge:test --continue`
  Expected: `BUILD SUCCESSFUL`

- [ ] **Step 8: Commit** — `feat: add v2 model sharing packets`

---

### Task 3: VRoid Hub API のエラー分類と安全なダウンロード

**Files:**
- Modify: `vroidhub/VRoidHubApi.kt`、`client/VrmModClient.kt`、`network/MultiplayModelHandler.kt`（呼び出し側）
- Test: `vroidhub/VRoidHubApiTest.kt`

**Interfaces:**
- Produces:

  ```kotlin
  class VRoidHubException(val status: Int, message: String) : RuntimeException(message)
  class NotLoggedInException : RuntimeException("Not logged in to VRoid Hub")
  class ModelTooLargeException(maxBytes: Long) : RuntimeException("Model exceeds $maxBytes bytes")
  enum class FailureKind { RATE_LIMITED, UNAUTHORIZED, REJECTED, TRANSIENT, TOO_LARGE, BROKEN }
  fun failureKind(e: Throwable): FailureKind

  // VRoidHubApi
  internal var baseUrl: String                 // 既定 "https://hub.vroid.com"
  fun downloadModel(licenseId: String, accessToken: String?, maxBytes: Long = Long.MAX_VALUE, timeoutMs: Long = 300_000): Result<ByteArray>
  fun downloadSharedModel(licenseId: String, accessToken: String?, maxBytes: Long): Result<ByteArray>
  fun areAutoRequestsPaused(nowMs: Long): Boolean
  ```

- 削除: `getDownloadUrl`、`downloadVrm`

- [ ] **Step 1: 失敗するテストを書く**

  `HttpServer` を `127.0.0.1` の空きポートで立て（`executor` はキャッシュ型スレッドプール）、`VRoidHubApi.baseUrl` を差し替え、`@AfterEach` で戻す。`/api/download_licenses/L1/download` は、届いた `Authorization` を記録して応答する。

  ```kotlin
  @Test fun `failure kinds`() {
      assertEquals(RATE_LIMITED, failureKind(VRoidHubException(429, "")))
      assertEquals(UNAUTHORIZED, failureKind(VRoidHubException(401, "")))
      assertEquals(UNAUTHORIZED, failureKind(NotLoggedInException()))
      for (s in listOf(400, 403, 404)) assertEquals(REJECTED, failureKind(VRoidHubException(s, "")))
      for (s in listOf(200, 408, 500, 503)) assertEquals(TRANSIENT, failureKind(VRoidHubException(s, "")))
      assertEquals(TRANSIENT, failureKind(IOException()))
      assertEquals(TOO_LARGE, failureKind(ModelTooLargeException(1)))
      assertEquals(BROKEN, failureKind(IllegalStateException()))
  }
  @Test fun `downloads plain and gzipped models`()          // どちらも元のバイト列と一致する
  @Test fun `model of exactly the limit is accepted`()      // 1000バイト、maxBytes = 1000
  @Test fun `size limit applies after decompression`()      // 0埋め1MBを gzip、maxBytes = 1000 → ModelTooLargeException
  @Test fun `works without a token`()                       // accessToken = null → Authorization が付かず成功する
  @Test fun `retries once without the token on 401 and 403`() {
      // トークン付きなら status、なしなら 302 を返す
      for (status in listOf(401, 403)) { /* 成功し、記録が ["Bearer t", null] になる */ }
  }
  @Test fun `does not retry on 404`()                       // 失敗し、要求は1回、status は 404
  @Test fun `storage failure is transient`()                // トークン付きの downloadSharedModel でリダイレクト先が 403 → failureKind は TRANSIENT、API への要求は1回
  @Test fun `stalled download is aborted`()                 // 10バイトだけ送って止まる。timeoutMs = 300 → 3秒以内に TRANSIENT で失敗
  @Test fun `429 pauses automatic requests for five minutes`() {
      // 429 を1回受けたあと
      val now = System.currentTimeMillis()
      assertTrue(VRoidHubApi.areAutoRequestsPaused(now + 290_000))
      assertFalse(VRoidHubApi.areAutoRequestsPaused(now + 301_000))
  }
  @Test fun `unexpected body is transient`()                // 200 で HTML を返す → getHearts の失敗が TRANSIENT
  ```

- [ ] **Step 2: テストが失敗することを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "net.narazaka.vrmmod.vroidhub.VRoidHubApiTest"`
  Expected: コンパイルエラー

- [ ] **Step 3: 実装する**

  - 2xx 以外（`/download` では 302 以外）は `VRoidHubException(status)`。429 なら、その場で5分の停止を記録する。JSON を解釈できない応答と `data` のない応答は `IOException` にする
  - リダイレクト先の失敗は、ステータスによらず `IOException` にする
  - 接続のタイムアウトは10秒、応答ヘッダーまでは30秒
  - 本体は `BodyHandlers.ofInputStream()` で受け、先頭2バイト（`1F 8B`）で gzip を見分け、展開後のバイト数を数えながら読む。`timeoutMs` を過ぎたら、`CompletableFuture.delayedExecutor` から元のストリームを閉じて打ち切る
  - `downloadSharedModel` は、トークン付きで 401 / 403 のときだけ、トークンなしで1回取り直す

- [ ] **Step 4: 呼び出し側を置き換える**

  自分のモデルは `downloadModel(license.id, token.accessToken)`、他プレイヤーのモデルは `downloadSharedModel(licenseId, accessToken, Long.MAX_VALUE)` を使う（上限は Task 8 で渡す）。

- [ ] **Step 5: テストが通ることを確認する** — Step 2 のコマンドで `BUILD SUCCESSFUL`

- [ ] **Step 6: Commit** — `feat: classify VRoid Hub errors and limit download size`

---

### Task 4: スコープとトークン更新

**Files:**
- Modify: `vroidhub/VRoidHubAuth.kt`、`vroidhub/VRoidHubConfig.kt`、`vroidhub/VRoidHubModels.kt`（`TokenResponse.scope: String = ""`）、`client/VrmModClient.kt`、`client/VrmModScreen.kt`、`network/MultiplayModelHandler.kt`
- Test: `vroidhub/VRoidHubAuthTest.kt`、`vroidhub/VRoidHubConfigTest.kt`

**Interfaces:**
- Consumes: `VRoidHubApi.baseUrl`、`failureKind`、`NotLoggedInException`（Task 3）
- Produces:

  ```kotlin
  data class VRoidHubConfig(val clientId: String = "", val clientSecret: String = "", val scope: String = "multiplay default")
  data class SavedToken(/* 既存 */, val scope: String = "")
  fun hasMultiplayScope(scope: String): Boolean        // 空白区切りの1語として "multiplay" を含む

  // VRoidHubAuth
  fun getValidToken(configDir: Path, config: VRoidHubConfig, rejectedAccessToken: String? = null): Result<SavedToken>
  fun <T> withToken(configDir: Path, config: VRoidHubConfig, block: (SavedToken) -> Result<T>): Result<T>
  ```

- [ ] **Step 1: 失敗するテストを書く**

  トークンの読み書きは `@TempDir`、`/oauth/token` は Task 3 と同じ `HttpServer` で模擬し、要求回数を数える。

  ```kotlin
  @Test fun `authorize URL requests the configured scope`() {
      assertTrue(url(VRoidHubConfig("id", "secret")).contains("&scope=multiplay%20default&"))
      assertTrue(url(VRoidHubConfig("id", "secret", "default")).contains("&scope=default&"))
  }
  @Test fun `multiplay scope is matched as a word`() {
      assertTrue(hasMultiplayScope("multiplay default")); assertTrue(hasMultiplayScope("default multiplay"))
      assertFalse(hasMultiplayScope("default")); assertFalse(hasMultiplayScope("")); assertFalse(hasMultiplayScope("multiplayer"))
  }
  @Test fun `token saved by an older version has no scope`()     // scope のない JSON → loadToken()!!.scope == ""
  @Test fun `config without scope uses the default`()            // scope のない secrets.json → "multiplay default"
  @Test fun `valid token is returned without a request`()        // 要求0回
  @Test fun `concurrent callers refresh only once`()             // 期限切れ、8スレッド同時 → 要求1回、全員が同じ新トークン
  @Test fun `refresh keeps the scope when the response omits it`()
  @Test fun `rejected token is refreshed even before expiry`()   // rejectedAccessToken が保存中のものと同じ → 要求1回。違う → 0回
  @Test fun `refused refresh means not logged in`()              // 400 → NotLoggedInException
  @Test fun `server error while refreshing is transient`()       // 503 → failureKind は TRANSIENT
  @Test fun `logout during refresh is respected`()               // 応答前に deleteToken → NotLoggedInException、ファイルは復活しない
  @Test fun `withToken refreshes and retries once on 401`()      // block が毎回 401 → 呼び出し2回で失敗
  ```

- [ ] **Step 2: テストが失敗することを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "net.narazaka.vrmmod.vroidhub.*"`
  Expected: コンパイルエラー

- [ ] **Step 3: 実装する**

  - `getValidToken` は `@Synchronized`。未ログインなら `NotLoggedInException`、期限内で `rejectedAccessToken` と違えばそのまま返し、それ以外は更新して保存する。更新の 4xx（429 を除く）は `NotLoggedInException` に変える
  - `deleteToken` は同期しない（画面が通信を待って固まるため）。更新後、ファイルが残っているときだけ保存する
  - `URLEncoder` の `+` は `%20` に置き換える
  - `VRoidHubAuth` の要求も `VRoidHubApi.baseUrl`、`VRoidHubException`、Task 3 と同じタイムアウトを使う

- [ ] **Step 4: 散らばった更新処理を置き換える**

  `VrmModClient`、`MultiplayModelHandler`、`VrmModScreen.initVRoidHub` の更新処理を `getValidToken` にする。画面の「更新」ボタンも同じ経路にし、期限切れでも動くようにする。
  Run: `grep -rn "refreshToken(" src/main/kotlin --include=*.kt`
  Expected: `VRoidHubAuth.kt` の中だけ

- [ ] **Step 5: テストが通ることを確認する** — Step 2 のコマンドで `BUILD SUCCESSFUL`

- [ ] **Step 6: Commit** — `feat: request multiplay scope and unify token refresh`

---

### Task 5: 設定、利用許可の確認、選んだモデルの記録

**Files:**
- Create: `vroidhub/VRoidHubSelection.kt`
- Modify: `client/VrmModConfig.kt`、`client/VrmModScreen.kt`、`src/main/resources/assets/vrmmod/lang/ja_jp.json`、`en_us.json`
- Test: `vroidhub/VRoidHubSelectionTest.kt`、`client/VrmModConfigTest.kt`

**Interfaces:**
- Consumes: `hasMultiplayScope`、`VRoidHubConfig.scope`（Task 4）
- Produces:

  ```kotlin
  data class VRoidHubSelection(val modelId: String = "", val isR18: Boolean = true, val shareable: Boolean? = null)
  enum class SharePermission { ALLOWED, OWN_NOT_ALLOWED, OTHERS_NOT_ALLOWED }
  fun CharacterModel.allowsAvatarUseByEveryone(): Boolean      // 今の getAllDisplayModels の判定をここに移す
  fun CharacterModel.isR18(): Boolean                          // is_r18 または is_adult
  fun sharePermission(model: CharacterModel, isOwn: Boolean): SharePermission
  fun resolveSelection(modelId: String, recorded: VRoidHubSelection?, cache: ApiResponseCache?): VRoidHubSelection?

  // VrmModConfig に追加
  val shareOwnModel: Boolean = true
  val showOtherPlayerModels: Boolean = true
  val showR18Models: Boolean = false
  val maxOtherPlayerModels: Int = 10
  val maxOtherPlayerModelMegabytes: Int = 50
  val vroidHubSelection: VRoidHubSelection? = null
  ```

- [ ] **Step 1: 失敗するテストを書く**

  ```kotlin
  class VRoidHubSelectionTest {
      private fun model(id: String = "1", available: Boolean = true, user: String = "everyone", avatar: String? = null, r18: Boolean = false) = CharacterModel(
          id = id, is_other_users_available = available,
          license = CharacterModelLicense(characterization_allowed_user = user),
          latest_character_model_version = avatar?.let { CharacterModelVersion("9", "1.0", VrmMeta(avatarPermission = it)) },
          age_limit = AgeLimit(is_r18 = r18),
      )

      @Test fun `both permissions are required`() {
          assertEquals(ALLOWED, sharePermission(model(), isOwn = true))
          assertEquals(ALLOWED, sharePermission(model(), isOwn = false))
          for (m in listOf(model(available = false), model(user = "author"), model(user = "everyone", avatar = "onlyAuthor"), model().copy(license = null))) {
              assertEquals(OWN_NOT_ALLOWED, sharePermission(m, isOwn = true))
              assertEquals(OTHERS_NOT_ALLOWED, sharePermission(m, isOwn = false))
          }
      }

      @Test fun `recorded selection wins when it is for the same model`() {
          val recorded = VRoidHubSelection("1", isR18 = false, shareable = true)
          assertEquals(recorded, resolveSelection("1", recorded, null))
      }

      @Test fun `record for another model is ignored`() {
          val recorded = VRoidHubSelection("2", isR18 = false, shareable = true)
          assertNull(resolveSelection("1", recorded, null))
          assertEquals(VRoidHubSelection("1", false, null),
              resolveSelection("1", recorded, ApiResponseCache(accountModels = listOf(model(available = false)))))
      }

      @Test fun `falls back to the cached model list`() {
          fun cache(own: List<CharacterModel> = emptyList(), hearts: List<CharacterModel> = emptyList()) = ApiResponseCache(accountModels = own, hearts = hearts)
          assertEquals(VRoidHubSelection("1", true, true), resolveSelection("1", null, cache(own = listOf(model(r18 = true)))))
          assertEquals(VRoidHubSelection("1", false, null), resolveSelection("1", null, cache(own = listOf(model(available = false)))))
          assertEquals(VRoidHubSelection("1", false, false), resolveSelection("1", null, cache(hearts = listOf(model(available = false)))))
          assertNull(resolveSelection("1", null, cache()))
      }
  }

  class VrmModConfigTest {
      @Test fun `config from an older version gets defaults`()   // {"vroidHubModelId":"1"} → 上の既定値どおり、vroidHubSelection は null
      @Test fun `selection survives save and load`()             // save → load で vroidHubSelection が一致
  }
  ```

- [ ] **Step 2: テストが失敗することを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "*VRoidHubSelectionTest" --tests "*VrmModConfigTest"`
  Expected: コンパイルエラー

- [ ] **Step 3: 判定と設定項目を実装する**

- [ ] **Step 4: 設定画面に「マルチプレイ」カテゴリを足す**

  「表示」カテゴリの次に、OAuth の設定がなくても表示する。順番と種類は、オン/オフ3つ、数値の入力欄2つ。`saveSettings` は `VrmModConfig(...)` を `oldConfig.copy(...)` に変え、`vroidHubSelection` などを落とさない。数値は `toIntOrNull()?.coerceIn(0, 100)`（容量は `1, 500`）とし、読めなければ以前の値を残す。手で書いた範囲外の値にも備え、使う側（Task 8）でも同じ範囲に丸める。

- [ ] **Step 5: モデルを選んだときの確認を入れる**

  `onModelConfirmed` で `sharePermission` を求める。`ALLOWED` は `shareable = true`、`OTHERS_NOT_ALLOWED` は `false`。`OWN_NOT_ALLOWED` は、`shareOwnModel` がオンで `hasMultiplayScope(vroidConfig.scope)` なら `ConfirmScreen(callback, title, message, yes, no)` を開き、答えを `shareable` にする。それ以外は `null`。どの場合も、記録（`vroidHubSelection`）を `vroidHubModelId` と同時に保存する。Esc は標準で「いいえ」になる。答えたら `this` に戻る。

- [ ] **Step 6: 一覧の取得失敗でキャッシュを消さないようにする**

  `fetchUserAndModels` で、ハートと自分のモデルの両方が成功したときだけ `saveApiCache` を呼ぶ。失敗した一覧は、キャッシュにある前回の一覧で代用する。

- [ ] **Step 7: 文言を足す**

  | キー | 日本語 | 英語 |
  |---|---|---|
  | `vrmmod.config.category.multiplayer` | マルチプレイ | Multiplayer |
  | `vrmmod.config.share_own_model` | 自分のモデルを他の人に見せる | Share my model |
  | `…share_own_model.tooltip` | VRoid Hub のモデルを、同じサーバーの人にも表示する | Show your VRoid Hub model to players on the same server |
  | `vrmmod.config.show_other_player_models` | 他の人のモデルを表示する | Show other players' models |
  | `…show_other_player_models.tooltip` | VRoid Hub へのログインは不要です | No VRoid Hub login required |
  | `vrmmod.config.show_r18_models` | R18 モデルを表示する | Show R18 models |
  | `…show_r18_models.tooltip` | 他の人が R18 のモデルを使っているときに表示する | Show other players' models rated R18 |
  | `vrmmod.config.max_other_player_models` | 同時に表示する人数の上限 | Max models shown |
  | `…max_other_player_models.tooltip` | 近くにいる人から順に表示する（0〜100、デフォルト: 10） | Nearest players first (0-100, default: 10) |
  | `vrmmod.config.max_other_player_model_mb` | 1体あたりの容量の上限(MB) | Max size per model (MB) |
  | `…max_other_player_model_mb.tooltip` | これより大きいモデルは表示しない（1〜500、デフォルト: 50） | Larger models are not shown (1-500, default: 50) |
  | `vrmmod.sharing.confirm.title` | このモデルを他の人にも見せますか？ | Share this model with other players? |
  | `vrmmod.sharing.confirm.message` | このモデルは、VRoid Hub で他の人の利用が許可されていません。共有すると、同じサーバーの人の端末にモデルデータが送られます。送ったデータは取り消せません。 | This model does not allow use by others on VRoid Hub. If you share it, the model data is sent to the computers of players on the same server. This cannot be undone. |
  | `vrmmod.sharing.confirm.share` | 共有する | Share |
  | `vrmmod.sharing.confirm.private` | 自分だけに表示 | Only show to me |

- [ ] **Step 8: テストとビルドが通ることを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "*VRoidHubSelectionTest" --tests "*VrmModConfigTest" :1.20.1-forge:compileKotlin`
  Expected: `BUILD SUCCESSFUL`

- [ ] **Step 9: Commit** — `feat: add multiplayer settings and share confirmation`

---

### Task 6: 自分のモデルをディスクに保存しない

**Files:**
- Create: `client/OwnVRoidHubModel.kt`
- Modify: `render/VrmPlayerManager.kt`、`vroidhub/VRoidHubModelCache.kt`、`client/VrmModClient.kt`、`client/VrmModScreen.kt`、`ja_jp.json`、`en_us.json`
- Test: `vroidhub/VRoidHubModelCacheTest.kt`

**Interfaces:**
- Consumes: `VRoidHubAuth.withToken`、`VRoidHubApi.downloadModel`、`failureKind`、`areAutoRequestsPaused`
- Produces:

  ```kotlin
  // VrmPlayerManager: loadFromBytes / loadLocal の末尾の引数
  onFailed: ((Throwable) -> Unit)? = null              // クライアントスレッドで呼ばれる

  // VRoidHubModelCache
  fun deleteLegacyModelFiles(gameDir: Path)

  object OwnVRoidHubModel {
      val loadedModelId: String?                       // 表示中の VRoid Hub モデル
      val loadingModelId: String?                      // 取得中・解析中・再試行待ち
      fun load(player: UUID, redownload: Boolean = false)
      fun tick(nowMs: Long)
      fun resume()                                     // 停止を解除し、必要なら読み込む
      fun onQuit()                                     // 表示の状態だけ消す。バイト列は残す
  }
  VrmModClient.showChat(key: String)
  ```

- [ ] **Step 1: 失敗するテストを書く**

  ```kotlin
  @Test fun `only saved models are deleted`(@TempDir gameDir: Path) {
      val dir = gameDir.resolve("cache/vrmmod/vroidhub").toFile().apply { mkdirs() }
      for (name in listOf("1_2.vrm", "3_4.vrm", "cache.json", "api-cache.json", "note.txt")) dir.resolve(name).writeText("{}")
      VRoidHubModelCache.deleteLegacyModelFiles(gameDir)
      assertEquals(setOf("api-cache.json", "note.txt"), dir.list()!!.toSet())
      VRoidHubModelCache.deleteLegacyModelFiles(gameDir)
  }
  ```

- [ ] **Step 2: テストが失敗することを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "*VRoidHubModelCacheTest"`
  Expected: コンパイルエラー

- [ ] **Step 3: ディスクへの保存を消す**

  `CacheEntry`、`CacheMetadata`、`getCachedModel`、`getCachedModelAnyVersion`、`cacheModel`、`loadMetadata`、`saveMetadata`、`findVersionId` を消す。`VrmModClient.init()` で `deleteLegacyModelFiles(Platform.getGameFolder())` を呼ぶ。

- [ ] **Step 4: `VrmPlayerManager` を直す**

  - `loading` の値を、読み込みごとの目印（`Any()`）にし、解析を始める前に登録する。登録や失敗の処理は、クライアントスレッドで `loading.remove(playerUUID, ticket)` が `true` のときだけ行う。これで `unload` や `clear` のあとに終わった読み込みは登録されない
  - テクスチャ登録の途中で失敗したら `unregisterTextures` を呼び、`onFailed` に渡す

- [ ] **Step 5: `OwnVRoidHubModel` を実装する**

  - `modelId` とバイト列を1組だけメモリに持つ。`redownload` でなく、`modelId` が同じなら取得せずに読み込む
  - 取得は `withToken { postDownloadLicense → downloadModel }`。応答時に選択中のモデルが変わっていたら捨てる
  - 失敗の扱い: `RATE_LIMITED` は停止が明けたら、`TRANSIENT` は60秒後に、`tick` から再試行する。それ以外は停止し、`UNAUTHORIZED` なら `vrmmod.vroidhub.own_model_need_login`、ほかは `vrmmod.vroidhub.own_model_failed` をチャットに1回出す。停止は `resume()` か `redownload` で解け、再接続では解けない
  - `load` の直前に `VrmPlayerManager.unload(player)` を呼ぶ（読み込み済みだと、`VrmPlayerManager` は何もせずに戻る）

- [ ] **Step 6: 呼び出し側をつなぐ**

  | きっかけ | 呼ぶもの |
  |---|---|
  | ワールド参加、設定の保存 | `load(uuid)`（保存のときは先に `resume()`） |
  | 一覧から選んだ | `load(uuid, redownload = true)` |
  | ログイン成功 | `resume()` |
  | ワールド退出 | `onQuit()` |
  | `ClientTickEvent.CLIENT_POST`、1秒ごと | `tick(System.currentTimeMillis())` |

  `VrmModClient.loadVRoidHubModel` と `loadVRoidHubModelFromScreen` は消す。`announceModel` は読み込み成功時の呼び出しだけ残す（Task 7 で消す）。

- [ ] **Step 7: 文言を足す**

  | キー | 日本語 | 英語 |
  |---|---|---|
  | `vrmmod.vroidhub.own_model_need_login` | [VRM Mod] VRoid Hub のモデルを表示するには、設定画面からログインしてください | [VRM Mod] Log in from the settings screen to show your VRoid Hub model |
  | `vrmmod.vroidhub.own_model_failed` | [VRM Mod] VRoid Hub のモデルを読み込めませんでした。設定画面でモデルを選び直してください | [VRM Mod] Could not load your VRoid Hub model. Please select a model again in the settings screen |

- [ ] **Step 8: 確認する**

  Run: `grep -rnE "\.vrm\"|writeBytes" src/main/kotlin/net/narazaka/vrmmod/vroidhub src/main/kotlin/net/narazaka/vrmmod/client src/main/kotlin/net/narazaka/vrmmod/network`
  Expected: `deleteLegacyModelFiles` の1行だけ
  Run: `./gradlew :1.21.4-fabric:test --tests "*VRoidHubModelCacheTest" :1.20.1-forge:compileKotlin`
  Expected: `BUILD SUCCESSFUL`

- [ ] **Step 9: Commit** — `feat: keep own VRoid Hub model in memory only`

---

### Task 7: 共有する側

**Files:**
- Create: `client/ModelShareState.kt`、`client/ModelSharing.kt`
- Modify: `client/VrmModClient.kt`（`announceModel` を消す）、`client/VrmModScreen.kt`、`ja_jp.json`、`en_us.json`
- Test: `client/ModelShareStateTest.kt`

**Interfaces:**
- Consumes: `SharedModel`、`VrmModClientNetwork`（Task 2）、`FailureKind`（Task 3）、`withToken`・`hasMultiplayScope`（Task 4）、`VRoidHubSelection`・`resolveSelection`（Task 5）、`OwnVRoidHubModel`・`showChat`（Task 6）
- Produces:

  ```kotlin
  enum class ShareBlocker(val messageKey: String) {
      SHARING_OFF("vrmmod.sharing.off"), APP_UNSUPPORTED("vrmmod.sharing.app_unsupported"),
      PRIVATE_MODEL("vrmmod.sharing.private_model"), NEED_RELOGIN("vrmmod.sharing.need_relogin"),
      NEED_RESELECT("vrmmod.sharing.need_reselect"), REJECTED("vrmmod.sharing.rejected"),
  }
  // 上の並び順で、最初に当てはまるものを返す。tokenScope の null は未ログイン
  fun findShareBlocker(shareOwnModel: Boolean, appScope: String, tokenScope: String?, selection: VRoidHubSelection?, stop: ShareBlocker?): ShareBlocker?

  sealed interface Desired {
      data object None : Desired
      data class Loading(val modelId: String) : Desired
      data class Share(val modelId: String, val scale: Float, val normalMode: NormalMode, val isR18: Boolean) : Desired
  }
  sealed interface ShareAction {
      data class Issue(val modelId: String, val ticket: Int) : ShareAction
      data class Announce(val model: SharedModel?) : ShareAction
  }
  class ModelShareState {
      val stop: ShareBlocker?
      fun tick(nowMs: Long, connected: Boolean, desired: Desired, requestsPaused: Boolean): List<ShareAction>
      fun onIssued(ticket: Int, license: DownloadLicense, nowMs: Long)
      fun onIssueFailed(ticket: Int, kind: FailureKind, nowMs: Long): ShareBlocker?   // 新しく停止したときだけ理由を返す
      fun onReselected()      // ライセンスを捨て、停止を解く
      fun resume()            // 停止だけを解く
      fun onDisconnected()    // 通知の記録だけを消す
  }
  internal fun licenseRenewAt(expiresAt: String, issuedAtMs: Long): Long

  object ModelSharing {
      fun currentBlocker(): ShareBlocker?
      fun refreshAccount()    // トークンとアプリのスコープ、選択の記録を読み直す
      fun tick(nowMs: Long); fun onJoin(); fun onQuit(); fun onReselected(); fun resume()
  }
  ```

- [ ] **Step 1: 失敗するテストを書く**

  ```kotlin
  class ModelShareStateTest {
      private val hour = 3_600_000L
      private val state = ModelShareState()
      private val share = Desired.Share("100", 0.9f, NormalMode.AUTO, isR18 = false)
      private fun license(id: String, issuedAt: Long) =
          DownloadLicense(id, "100", "200", Instant.ofEpochMilli(issuedAt + 24 * hour).toString())
      private fun shared(licenseId: String, scale: Float = 0.9f) = SharedModel("100", "200", licenseId, scale, NormalMode.AUTO, false)
      private fun tick(now: Long, desired: Desired = share, connected: Boolean = true, paused: Boolean = false) = state.tick(now, connected, desired, paused)
      private fun List<ShareAction>.ticket() = filterIsInstance<ShareAction.Issue>().single().ticket
      /** now に接続・発行・通知まで済ませる */
      private fun establish(now: Long = 0) { state.onIssued(tick(now).ticket(), license("L1", now), now); assertEquals(listOf(Announce(shared("L1"))), tick(now)) }

      @Test fun `connecting announces none once`() {
          assertEquals(listOf(Announce(null)), tick(0, Desired.Loading("100")))
          assertEquals(emptyList<ShareAction>(), tick(1000, Desired.Loading("100")))
      }
      @Test fun `issues once then announces once`() {
          val first = tick(0)
          assertEquals(Announce(null), first.first())
          assertEquals(emptyList<ShareAction>(), tick(1000))
          state.onIssued(first.ticket(), license("L1", 0), 2000)
          assertEquals(listOf(Announce(shared("L1"))), tick(2000))
          assertEquals(emptyList<ShareAction>(), tick(3000))
      }
      @Test fun `does nothing while not connected`() { assertEquals(emptyList<ShareAction>(), tick(0, connected = false)) }
      @Test fun `reconnecting reuses the license`() {
          establish(); state.onDisconnected()
          assertEquals(listOf(Announce(null), Announce(shared("L1"))), tick(5000))
      }
      @Test fun `reselecting issues a new license`() { establish(); state.onReselected(); assertEquals("100", (tick(1000).single() as Issue).modelId) }
      @Test fun `scale change keeps the license`() { establish(); assertEquals(listOf(Announce(shared("L1", 2f))), tick(1000, share.copy(scale = 2f))) }
      @Test fun `scale is clamped to what receivers accept`() { establish(); assertEquals(listOf(Announce(shared("L1", 10f))), tick(1000, share.copy(scale = 20f))) }

      @Test fun `reloading the same model keeps the announcement`() {
          establish()
          assertEquals(emptyList<ShareAction>(), tick(1000, Desired.Loading("100")))
          assertEquals(emptyList<ShareAction>(), tick(2000))
      }
      @Test fun `loading another model or none clears the announcement`() {
          establish(); assertEquals(listOf(Announce(null)), tick(1000, Desired.Loading("999")))
          assertEquals(listOf(Announce(shared("L1"))), tick(2000)); assertEquals(listOf(Announce(null)), tick(3000, Desired.None))
      }
      @Test fun `renews one hour before expiry without clearing`() {
          establish()
          assertEquals(emptyList<ShareAction>(), tick(23 * hour - 1))
          val renew = tick(23 * hour + 1)
          assertEquals(1, renew.size)
          assertEquals(emptyList<ShareAction>(), tick(23 * hour + 1000))
          state.onIssued(renew.ticket(), license("L2", 23 * hour), 23 * hour + 2000)
          assertEquals(listOf(Announce(shared("L2"))), tick(23 * hour + 2000))
      }
      @Test fun `stale response is discarded`() {
          val old = tick(0).ticket(); tick(1000, Desired.None)
          state.onIssued(old, license("L1", 0), 2000)
          assertNotEquals(old, tick(3000).ticket())
      }
      @Test fun `no request while paused`() { assertEquals(listOf(Announce(null)), tick(0, paused = true)) }
      @Test fun `transient failure retries after a minute`() {
          assertNull(state.onIssueFailed(tick(0).ticket(), TRANSIENT, 0))
          assertEquals(emptyList<ShareAction>(), tick(59_000)); assertEquals(1, tick(60_000).size)
      }
      @Test fun `rejection stops until resumed`() {
          assertEquals(REJECTED, state.onIssueFailed(tick(0).ticket(), FailureKind.REJECTED, 0))
          state.onDisconnected()
          assertEquals(listOf(Announce(null)), tick(10 * hour))
          state.resume(); assertEquals(1, tick(10 * hour + 1000).size)
      }
      @Test fun `rejection while sharing clears the announcement`() {
          establish(); state.onIssueFailed(tick(23 * hour).ticket(), FailureKind.REJECTED, 23 * hour)
          assertEquals(listOf(Announce(null)), tick(23 * hour + 1000))
      }
      @Test fun `unauthorized asks to log in again`() { assertEquals(NEED_RELOGIN, state.onIssueFailed(tick(0).ticket(), UNAUTHORIZED, 0)) }

      @Test fun `renewal time tolerates a wrong clock`() {
          val issued = 1_000_000_000_000L
          fun at(h: Long) = Instant.ofEpochMilli(issued + h * hour).toString()
          assertEquals(issued + 23 * hour, licenseRenewAt(at(24), issued))
          assertEquals(issued + 23 * hour, licenseRenewAt(at(30), issued))
          for (bad in listOf(at(-5), at(1), "", "broken")) assertEquals(issued + 22 * hour, licenseRenewAt(bad, issued))
          assertEquals(1_788_000_000_000L + 23 * hour, licenseRenewAt(
              OffsetDateTime.ofInstant(Instant.ofEpochMilli(1_788_000_000_000L + 24 * hour), ZoneOffset.ofHours(9)).toString(), 1_788_000_000_000L))
      }

      @Test fun `blockers in order`() {
          val ok = VRoidHubSelection("1", false, true); val scope = "multiplay default"
          assertNull(findShareBlocker(true, scope, scope, ok, null))
          assertEquals(SHARING_OFF, findShareBlocker(false, "default", null, null, REJECTED))
          assertEquals(APP_UNSUPPORTED, findShareBlocker(true, "default", "default", null, null))
          assertEquals(PRIVATE_MODEL, findShareBlocker(true, scope, "default", ok.copy(shareable = false), null))
          assertEquals(NEED_RELOGIN, findShareBlocker(true, scope, "", ok, null))
          assertEquals(NEED_RELOGIN, findShareBlocker(true, scope, null, null, null))
          assertEquals(NEED_RESELECT, findShareBlocker(true, scope, scope, ok.copy(shareable = null), null))
          assertEquals(NEED_RESELECT, findShareBlocker(true, scope, scope, null, null))
          assertEquals(REJECTED, findShareBlocker(true, scope, scope, ok, REJECTED))
      }
  }
  ```

- [ ] **Step 2: テストが失敗することを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "*ModelShareStateTest"`
  Expected: コンパイルエラー

- [ ] **Step 3: `ModelShareState.kt` を実装する**

  - 期限: `min(expires_at − 1時間, 発行 + 23時間)` に再発行する。解釈できない、または発行時点ですでに過ぎているなら、発行 + 22時間とする（設計書の「23時間後を期限とみなす」の1時間前）
  - 新しく通知するのは、再発行の時刻を過ぎていないライセンスだけとする。更新中は前の通知を保つ
  - 停止中は `Desired.None` と同じに扱う。`TRANSIENT` `BROKEN` `TOO_LARGE` は60秒後に再試行する

- [ ] **Step 4: `ModelSharing` を実装する**

  - `connected` は `VrmModClientNetwork.canServerReceive()` かつ（`mc.singleplayerServer == null` または `isPublished`）。参加直後の `null` も、この条件を満たした最初の tick で送る
  - `desired` は、モデルソースが VRoid Hub で `currentBlocker()` が `null` のとき、`OwnVRoidHubModel.loadedModelId` があれば `Share`（スケールと法線モードは `VrmPlayerManager.get(自分)` の `cachedScale` と `animationConfig.normalMode`）、`loadingModelId` があれば `Loading`。それ以外は `None`
  - `currentBlocker()` は、VRoid Hub のモデルを使っていないときは `null`
  - ディスクの読み取りは `refreshAccount()` だけで行う。呼ぶのは、ワールド参加、ログイン、ログアウト、一覧の取得完了、モデルの選択、設定の保存のとき
  - 発行は `withToken { postDownloadLicenseMultiplay }` を `Util.ioPool()` で行う
  - チャット: `connected` のときに `NEED_RELOGIN` か `NEED_RESELECT` なら、起動ごとに各1回。`onIssueFailed` が理由を返したら、そのつど出す

- [ ] **Step 5: 画面とイベントをつなぐ**

  参加・退出・1秒ごとの tick は Task 6 と同じ場所に足す。`onReselected()` は一覧から選んだとき、`resume()` はログイン成功と設定の保存のときに呼ぶ。VRoid Hub タブの右上（`width / 2 + 5, 34`、色 `0xFFAA00`）に、`currentBlocker()` の文言を常時表示する。

- [ ] **Step 6: 文言を足す**

  チャットに出すときは、先頭に `[VRM Mod] ` を付ける。

  | キー | 日本語 | 英語 |
  |---|---|---|
  | `vrmmod.sharing.off` | 他の人に見せる設定がオフです | Sharing is turned off |
  | `vrmmod.sharing.app_unsupported` | この環境では共有できません | Sharing is not available in this environment |
  | `vrmmod.sharing.private_model` | このモデルは自分だけに表示されます | This model is only shown to you |
  | `vrmmod.sharing.need_relogin` | 他の人に見せるには、VRoid Hub に再ログインしてください | Log in to VRoid Hub again to share your model |
  | `vrmmod.sharing.need_reselect` | 共有するにはモデルを選び直してください | Select your model again to share it |
  | `vrmmod.sharing.rejected` | このモデルは共有できません | This model cannot be shared |

- [ ] **Step 7: テストとビルドが通ることを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "*ModelShareStateTest" :1.21.1-neoforge:compileKotlin :1.20.1-forge:compileKotlin`
  Expected: `BUILD SUCCESSFUL`

- [ ] **Step 8: Commit** — `feat: share own model with multiplay licenses`

---

### Task 8: 見る側

**Files:**
- Create: `network/OtherPlayerModelTracker.kt`
- Modify: `network/MultiplayModelHandler.kt`、`client/VrmModClient.kt`
- Test: `network/OtherPlayerModelTrackerTest.kt`

**Interfaces:**
- Consumes: `SharedModel`、`FailureKind`、`downloadSharedModel`、`areAutoRequestsPaused`、`VrmPlayerManager` の `onFailed`、`VrmModConfig` の追加項目
- Produces:

  ```kotlin
  class OtherPlayerModelTracker {
      data class Settings(val showOthers: Boolean, val showR18: Boolean, val maxModels: Int, val maxMegabytes: Int)
      data class Fetch(val player: UUID, val model: SharedModel, val generation: Long)
      data class Update(val unload: Boolean, val newScale: Float?)
      data class Plan(val unload: List<UUID>, val fetch: List<Fetch>)

      fun update(player: UUID, model: SharedModel?): Update
      fun tick(nowMs: Long, nearby: List<UUID>, settings: Settings, requestsPaused: Boolean): Plan   // nearby は近い順
      fun isCurrent(fetch: Fetch): Boolean
      fun onShown(fetch: Fetch): Float?                    // 適用するスケール。古い結果なら null
      fun onFailed(fetch: Fetch, kind: FailureKind, nowMs: Long)
      fun clear()
  }
  // MultiplayModelHandler
  fun handlePlayerModel(payload: PlayerModelPayload); fun tick(nowMs: Long); fun reset()
  ```

- [ ] **Step 1: 失敗するテストを書く**

  ```kotlin
  class OtherPlayerModelTrackerTest {
      private val a = UUID(0, 1); private val b = UUID(0, 2); private val c = UUID(0, 3)
      private val on = Settings(showOthers = true, showR18 = false, maxModels = 10, maxMegabytes = 50)
      private val model = SharedModel("1", "1", "L1", 1f, NormalMode.AUTO, false)
      private val tracker = OtherPlayerModelTracker()
      private fun tick(now: Long, vararg nearby: UUID, settings: Settings = on, paused: Boolean = false) = tracker.tick(now, nearby.toList(), settings, paused)
      private fun Plan.players() = fetch.map { it.player }
      /** now に取得して表示まで済ませる */
      private fun show(now: Long, vararg players: UUID) { for (p in players) { tracker.update(p, model); tracker.onShown(tick(now, p).fetch.single()) } }

      @Test fun `fetches the nearest two first`() {
          for (p in listOf(a, b, c)) tracker.update(p, model)
          val plan = tick(0, c, a, b)
          assertEquals(listOf(c, a), plan.players())
          assertEquals(1f, tracker.onShown(plan.fetch[0]))
          assertEquals(listOf(b), tick(1000, c, a, b).players())
      }
      @Test fun `ignores players who are not nearby`() { tracker.update(a, model); assertEquals(emptyList<UUID>(), tick(0).players()) }
      @Test fun `no request while paused`() { tracker.update(a, model); assertEquals(emptyList<UUID>(), tick(0, a, paused = true).players()) }

      @Test fun `license renewal keeps the model`() {
          show(0, a)
          assertEquals(Update(false, null), tracker.update(a, model.copy(licenseId = "L2")))
          assertEquals(Plan(emptyList(), emptyList()), tick(60_000, a))
      }
      @Test fun `model, version or normal mode change reloads after the interval`() {
          for ((i, changed) in listOf(model.copy(modelId = "2"), model.copy(versionId = "2"), model.copy(normalMode = NormalMode.ON)).withIndex()) {
              val start = i * 1_000_000L; val p = UUID(1, i.toLong())
              tracker.clear(); show(start, p)
              assertEquals(Update(true, null), tracker.update(p, changed))
              assertEquals(emptyList<UUID>(), tick(start + 29_999, p).players()); assertEquals(listOf(p), tick(start + 30_000, p).players())
          }
      }
      @Test fun `toggling the announcement does not bypass the interval`() {
          show(0, a)
          assertEquals(Update(true, null), tracker.update(a, null)); tracker.update(a, model)
          assertEquals(emptyList<UUID>(), tick(1000, a).players()); assertEquals(listOf(a), tick(30_000, a).players())
      }
      @Test fun `scale change applies without reloading`() {
          show(0, a); assertEquals(Update(false, 2f), tracker.update(a, model.copy(scale = 2f)))
          tracker.update(b, model); val fetch = tick(0, b).fetch.single()
          assertEquals(Update(false, null), tracker.update(b, model.copy(scale = 3f))); assertEquals(3f, tracker.onShown(fetch))
      }

      @Test fun `limit frees the longest unseen player`() {
          val two = on.copy(maxModels = 2)
          show(0, a); show(1000, b); tracker.update(c, model)
          val plan = tick(2000, c, settings = two)
          assertEquals(listOf(a), plan.unload); assertEquals(listOf(c), plan.players())
      }
      @Test fun `limit does not swap nearby players`() {
          show(0, a); tracker.update(b, model)
          assertEquals(Plan(emptyList(), emptyList()), tick(1000, b, a, settings = on.copy(maxModels = 1)))
      }
      @Test fun `lowering the limit unloads the farthest`() {
          show(0, a, b)
          assertEquals(listOf(b), tick(1000, a, b, settings = on.copy(maxModels = 1)).unload)
          assertEquals(listOf(a), tick(2000, a, b, settings = on.copy(maxModels = 0)).unload)
      }
      @Test fun `turning display off unloads and on refetches`() {
          show(0, a)
          assertEquals(listOf(a), tick(1000, a, settings = on.copy(showOthers = false)).unload)
          assertEquals(listOf(a), tick(30_000, a).players())
      }
      @Test fun `R18 models follow the setting`() {
          val r18 = on.copy(showR18 = true)
          tracker.update(a, model.copy(isR18 = true))
          assertEquals(emptyList<UUID>(), tick(0, a).players())
          tracker.onShown(tick(1000, a, settings = r18).fetch.single())
          assertEquals(listOf(a), tick(2000, a).unload)
      }

      private fun failed(kind: FailureKind): Fetch { tracker.update(a, model); return tick(0, a).fetch.single().also { tracker.onFailed(it, kind, 0) } }
      @Test fun `transient failure retries after a minute`() { failed(TRANSIENT); assertEquals(emptyList<UUID>(), tick(59_999, a).players()); assertEquals(listOf(a), tick(60_000, a).players()) }
      @Test fun `rate limited fetch is retried later`() { failed(RATE_LIMITED); assertEquals(listOf(a), tick(300_000, a).players()) }
      @Test fun `rejected license waits for a new one`() {
          for (kind in listOf(REJECTED, UNAUTHORIZED, BROKEN, TOO_LARGE)) {
              tracker.clear(); failed(kind)
              assertEquals(emptyList<UUID>(), tick(3_600_000, a).players(), "$kind")
              tracker.update(a, model.copy(licenseId = "L2")); assertEquals(listOf(a), tick(3_601_000, a).players(), "$kind")
          }
      }
      @Test fun `too large model is retried when the limit changes`() {
          failed(TOO_LARGE); assertEquals(listOf(a), tick(30_000, a, settings = on.copy(maxMegabytes = 100)).players())
      }
      @Test fun `failure of an outdated license does not stop retries`() {
          tracker.update(a, model); val fetch = tick(0, a).fetch.single()
          tracker.update(a, model.copy(licenseId = "L2")); assertTrue(tracker.isCurrent(fetch))
          tracker.onFailed(fetch, REJECTED, 1000)
          assertEquals("L2", tick(30_000, a).fetch.single().model.licenseId)
      }
      @Test fun `outdated result is ignored`() {
          tracker.update(a, model); val fetch = tick(0, a).fetch.single(); tracker.update(a, null)
          assertFalse(tracker.isCurrent(fetch)); assertNull(tracker.onShown(fetch))
      }
  }
  ```

- [ ] **Step 2: テストが失敗することを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "*OtherPlayerModelTrackerTest"`
  Expected: コンパイルエラー

- [ ] **Step 3: `OtherPlayerModelTracker` を実装する**

  プレイヤーごとに、モデル、状態（未取得 / 取得中 / 表示中 / 失敗）、世代、最後に近くで見た時刻、再試行の時刻、失敗の種類を持つ。取得を始めた時刻は、`null` の通知で項目を消しても残す。1回の `tick` の順番:

  1. 近くの人の時刻を更新する
  2. 容量の上限が前回と違えば、`TOO_LARGE` の失敗を未取得に戻す
  3. 表示オフ、または非表示の R18 に当たる表示中・取得中の人を破棄する
  4. 上限を超えていれば、近くにいない人を最後に見た時刻が古い順に、足りなければ近くの遠い人から破棄する
  5. 停止中でなければ、近い順に取得を始める。枠がなければ、近くにいない人を同じ順に1人破棄し、いなければ終える

  破棄した人は未取得に戻し、世代を進めて、取得中の結果を無効にする。

- [ ] **Step 4: `MultiplayModelHandler` を書き直す**

  - `handlePlayerModel`: 自分宛ては無視する。`isValid()` でなければ警告ログを出して `null` として扱う。`Update` に従い、`VrmPlayerManager.unload` か、表示中の `cachedScale` の書き換えを行う
  - `tick`: `mc.level?.players()` から自分を除き、`distanceToSqr` の近い順に渡す。設定は `VrmModClient.currentConfig` を使い、人数は `0..100`、容量は `1..500` に丸める
  - 取得: `Util.ioPool()` で、期限内のトークンが保存されていれば添えて `downloadSharedModel` を呼ぶ。ここではトークンを更新しない。成功したら、クライアントスレッドで `isCurrent` を確かめ、`unload` してから `loadFromBytes` する。バイト列はどこにも残さない
  - 解析の失敗は `FailureKind.BROKEN` とする
  - 未ログインの案内（`showLoginNotificationOnce`）とメモリキャッシュを消す
  - `reset()` は、参加時と退出時の両方で呼ぶ（中継サーバーでの移動に備える）

- [ ] **Step 5: テストとビルドが通ることを確認する**

  Run: `./gradlew :1.21.4-fabric:test --tests "*OtherPlayerModelTrackerTest" :1.21.1-neoforge:compileKotlin :1.20.1-forge:compileKotlin`
  Expected: `BUILD SUCCESSFUL`

- [ ] **Step 6: Commit** — `feat: load nearby players' models without login`

---

### Task 9: 文書と全体の確認

**Files:**
- Modify: `README.md`、`README.en.md`、`docs/CURRENT_STATUS.md`

- [ ] **Step 1: README の「マルチプレイ同期」を書き換える**

  日英とも、次の内容にする:

  - 他の人のモデルを見るのに、VRoid Hub へのログインは要らない
  - 自分のモデルを見せるには、ログインしてモデルを選ぶ。v0.1.0 からの更新では再ログインが必要
  - 「モデル登録者以外の利用」を許可していない自分のモデルは、確認画面で同意した場合だけ共有される。許可されていない他人のモデルは共有されない
  - 共有すると、同じサーバーの人の端末にモデルデータが送られる
  - ローカルの `.vrm` ファイルは共有されない
  - サーバーとクライアントの両方に、同じ版が必要。v0.1.0 が混ざると互いのモデルは見えないが、接続はできる
  - VRoid Hub のモデルはディスクに保存しないので、起動ごとにダウンロードし、オフラインでは表示できない
  - 「マルチプレイ」カテゴリの5つの設定と既定値

- [ ] **Step 2: `docs/CURRENT_STATUS.md` を更新する**

  「マルチプレイ VRoid Hub モデル同期」の節を新しい仕組みに書き換え、設計書・計画書の一覧にこの2つを足す。`runClient2` が専用の実行フォルダを使うことも書く。

- [ ] **Step 3: 全体を確認する**

  Run: `./gradlew :1.21.4-fabric:test :1.21.1-neoforge:test :1.20.1-fabric:test :1.20.1-forge:test --continue`
  Expected: `BUILD SUCCESSFUL`、失敗0件
  Run: `./gradlew chiseledBuild -x test`
  Expected: `BUILD SUCCESSFUL`、6バリアントの JAR ができる
  Run: Task 1 の Step 9 のコマンド
  Expected: Task 1 の Step 9 と同じ
  Run: `git diff --stat master...HEAD -- gradle.properties src/main/java src/main/kotlin/net/narazaka/vrmmod/render/VrmRenderer.kt src/main/kotlin/net/narazaka/vrmmod/render/VrmFirstPersonRenderer.kt`
  Expected: 出力なし

- [ ] **Step 4: Commit** — `docs: update multiplayer sync documentation`

- [ ] **Step 5: 実機での確認を所有者に渡す**

  認証情報と EULA への同意が必要なので、設計書の「実機での確認」の表は所有者の手元で行う。未確認の項目として、作業の報告に明記する。
