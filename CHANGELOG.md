# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.110.0] - 2026-12-24

### Added

- Troubleshooting mode, SDK logs now sent to Wingify to monitor issues in SDK.

## [1.105.0] - 2026-12-24

### Added

- Added support for **custom attributes** on user context for pre-segmentation and automatic post-segmentation.
- Settings may include an account-level `customAttributes` allow-list; context keys are validated against it.
- Segment DSL supports the `custom_attribute` operator (same operand operators as `custom_variable`).
- When a leaf contains both `custom_variable` and `custom_attribute`, both are evaluated (AND).
- Validated custom attributes are automatically attached to `vwo_variationShown` visitor props for post-segmentation.
- Added `sdkStateListener` to `WingifyInitOptions`, delivering `SDKState` transitions during initialization: `SDK_INITIALIZING`, then `SDK_INITIALIZED` on success or `SDK_INIT_FAILED` on failure, each fired before the matching `init` success/failure callback. A listener that throws is logged and never fails the init. A successful init whose first settings carry panic reports `SDK_TURNED_OFF`, and a later panic latch/clear moves the state between `SDK_TURNED_OFF` and `SDK_INITIALIZED`.
- Added `SDK_INIT_FAILED` and `SDK_TURNED_OFF` to `SDKState`. A failed first init now reports `SDK_INIT_FAILED` instead of `SDK_NOT_INITIALIZED`, so a failed account is distinguishable from one that never started, and panic is reported as a state instead of a separate boolean. A settings fetch or schema failure during polling never moves the state back to `SDK_INIT_FAILED`, and a failed first init no longer starts polling.

```kotlin
val userContext = VWOUserContext()
userContext.id = "user_123"
userContext.customVariables = mutableMapOf("cus_variable_name" to "cus_variable_value")
userContext.customAttributes = mutableMapOf("cus_attr_name" to "cus_attribute_value")
```

### Changed

- Renamed the existing `SDKState` values to the `SDK_` prefix so every value follows one convention that matches the lifecycle status names used by the other VWO FME SDKs: `NOT_INITIALIZED` → `SDK_NOT_INITIALIZED`, `INITIALIZING` → `SDK_INITIALIZING`, `INITIALIZED` → `SDK_INITIALIZED`. These values were not reachable from any public API before this release, so no released integration is affected; callers comparing by name must update the names. Compare states by name, not `ordinal`.
- Added `getState()` to read the current `SDKState` on demand, both as a static `Wingify.getState(accountId, sdkKey)` that works while initialization is still in flight and as an instance `wingifyClient.getState()`. Both are safe to call from any thread.
- Added the same APIs under the legacy `com.vwo` package: `VWO.getState(accountId, sdkKey)` and `vwoClient.getState()`. Both are deprecated aliases that delegate to `Wingify`.

### Fixed

- `/check-attribute` GET no longer fails when the gateway returns `application/json` instead of `application/javascript`.
- A failed settings fetch now falls back to the last stored settings snapshot even when `cachedSettingsExpiryTime` is `0` (the default) or the snapshot has expired, so a device starting offline initializes successfully instead of failing with `SDK_INIT_FAILED`. Previously the fallback was gated on `cachedSettingsExpiryTime != 0`, so the default configuration discarded the stored snapshot and init ended with no settings.

## [1.100.0] - 2026-12-22

### Added

- Settings may include `retiredFlagKeys` (flag key → event names). When a feature flag or tracked event is missing from live configuration but listed as retired, the SDK still logs `FEATURE_NOT_FOUND` / `EVENT_NOT_FOUND` locally and does not send those errors to DaCDN.

## [1.95.0] - 2026-12-08

### Added

- Added `hasConsented` on `WingifyUserContext` / `VWOUserContext` (default `true` for backward compatibility). When `false`, the SDK is no-op for that user only: no flag decision, feature flag disabled, variables return defaults, and no user events are sent to the backend. Internal events (init, usageStats, debug) are unaffected.

  Call `setHasConsented(context, false)` to withdraw and delete stored decisions for that user (every feature, across initialized SDK instances) when `id` or `shouldUseDeviceIdAsUserId` is set; otherwise consent is withdrawn immediately and storage is wiped on the first later gated API call once the user is identifiable (a warning is logged). Setting consent back to `true` does not restore deleted data. Assigning `hasConsented` only updates the flag; the next gated API call also wipes storage once the user can be identified. Built-in storage matches the exact stored `userId` (so `1` does not delete `user_1`). Custom `Connector` implementations must override `remove`; when `featureKey` is `null`, delete all features for that user. The default `remove` is a no-op.

```kotlin
val userContext = WingifyUserContext()
userContext.id = "user_123"
client.setHasConsented(userContext, false)
```

```java
WingifyUserContext userContext = new WingifyUserContext();
userContext.setId("user_123");
client.setHasConsented(userContext, false);
```

## [1.90.0] - 2026-12-04

### Added

- Local pre-segmentation for **Pulse** (Wingify Insights Mobile) survey events. Feature flags, rollouts, and personalize rules can now target users from on-device survey activity. Configure the audience in the Wingify application; `getFlag()`, `getFlags()`, `fetchFlag()`, and `fetchFlags()` evaluate those conditions locally. No survey keys in application code, and no gateway is required.

  Survey-level events: displayed, attempted, completed, closed, reached thank-you. Question-level: displayed, attempted, submitted. A condition can apply to any survey, a specific survey, any question in a survey, or a specific question.

  Displayed and attempted conditions match whether the event is present. Submitted answers match exact values, wildcards, and comparison operators. NPS questions match dashboard categories **promoter** (9–10), **passive** (7–8), and **detractor** (0–6), including `lte` / `gte` / `eq` bounds on those categories. An "Other" option matches the typed answer.

  Requires Insights Mobile in the same app, writing survey events for the same user id as `WingifyUserContext.id` / `VWOUserContext.id`. Missing events fail the condition; exclude users with a `not` rule in the audience.

## [1.85.0] - 2026-11-25

### Added

- Added `fetchFlag()` and `fetchFlags()` to evaluate feature flags without enqueueing `vwo_variationShown`. Both calls are synchronous. `fetchFlag()` returns one `GetFlag`. `fetchFlags()` matches `getFlags()`: pass feature keys, or `null` / empty to evaluate every flag in settings, and returns a `FlagCollection`.

  Call `GetFlag.exposeResult()` when that result is shown, including each flag from `fetchFlags()`. It returns `true` when a deferred impression was enqueued, and `false` when there is nothing to send or it was already sent. A later default `getFlag()` / `getFlags()` does not auto-send a decision left with `variationShownSent=false`.

  Added `exposeResult(featureKey, context)` on the client for the case where the flag object from an earlier process is gone. It rebuilds the deferred impression from local storage, so a `fetchFlag()` / `fetchFlags()` decision can still be exposed after process death. It returns `false` when there is no valid stored decision, it was already sent, or settings are missing. While panic mode is latched it returns `false` and leaves the decision pending, so retry after panic clears.

  ```kotlin
  // Kotlin — Wingify (recommended)
  wingifyClient.exposeResult("checkout", context)

  // Kotlin — VWO (legacy)
  vwoClient.exposeResult("checkout", context)
  ```

  ```kotlin
  // Kotlin — Wingify (recommended)
  val checkout = wingifyClient.fetchFlag("checkout", context)
  if (checkout.isEnabled()) {
      val theme = checkout.getVariable("theme", "light") as String
      checkout.exposeResult()
  }

  val flags = wingifyClient.fetchFlags(arrayOf("checkout", "pricing"), context)
  flags.get("checkout").exposeResult()

  // Kotlin — VWO (legacy)
  val vwoCheckout = vwoClient.fetchFlag("checkout", context)
  vwoCheckout.exposeResult()
  val vwoFlags = vwoClient.fetchFlags(arrayOf("checkout", "pricing"), context)
  vwoFlags.get("pricing").exposeResult()
  ```

  ```java
  // Java — Wingify (recommended)
  GetFlag checkout = wingifyClient.fetchFlag("checkout", context);
  if (checkout.isEnabled()) {
      String theme = (String) checkout.getVariable("theme", "light");
      checkout.exposeResult();
  }

  FlagCollection flags = wingifyClient.fetchFlags(new String[] {"checkout", "pricing"}, context);
  flags.get("checkout").exposeResult();

  // Java — VWO (legacy)
  GetFlag vwoCheckout = vwoClient.fetchFlag("checkout", context);
  vwoCheckout.exposeResult();
  FlagCollection vwoFlags = vwoClient.fetchFlags(new String[] {"checkout", "pricing"}, context);
  vwoFlags.get("pricing").exposeResult();
  ```

### Fixed

- Flags that evaluated **disabled** now persist their decision to storage, like enabled flags already did. Previously the storage write sat inside the enabled branch, so a disabled `fetchFlag()` / `fetchFlags()` left no sticky record: the deferred impact-campaign impression could not be rebuilt after process death, and every later call re-evaluated from scratch instead of serving the stored decision. Enabled flags are unaffected.

- On accounts with user-tracking (MAU) billing, `fetchFlag()` / `fetchFlags()` now sends the `vwo_feTrackUsage` event. A stashed impression was never dispatched to the server, so it cannot cover the evaluation for billing; previously the stash suppressed the event entirely, so a prefetch-only integration was never billed. An impression that is actually sent still suppresses it, and `exposeResult()` never adds a second MAU event.

## [1.81.0] - 2026-10-28

### Changed

- Request user-agent strings now use a standard product/version form, for example `VWO_FME_Android/1.81.0 (Android 16)`. The product name and SDK version are separated so they can be parsed, and the device model and OS version stay in the comment.

## [1.80.0] - 2026-10-16

### Added

- Added panic mode support. When the server signals panic, `getFlag()` returns a disabled flag and other SDK APIs are blocked until the signal is cleared. The SDK also honors a force-settings-refresh signal so it can fetch updated configuration immediately.

## [1.76.0] - 2026-10-09

### Added

- Local pre-segmentation for operating system and device type (mobile, tablet, tv). `os` and `device_type` are evaluated on-device and no longer flag a gateway fetch; leftover `browser_string`/`device` OR criteria still use the gateway user-agent parser.

## [1.75.2] - 2026-10-09

### Added

- Added `getFlags()` to evaluate multiple feature flags in one call. Pass feature keys to evaluate a subset, or `null` / empty to evaluate every flag in settings. The call is synchronous and returns a `FlagCollection` keyed by feature key.

  Use `get(featureKey)` for a single result (`isEnabled()`, `getVariable()`, `getVariables()` — same as `getFlag()`). A missing key returns a **disabled** flag, not null. Use `keys()`, `size()`, and `iterator()` to inspect or walk the whole collection.

  Independent flags are evaluated in parallel. Flags that share a mutually exclusive group (MEG) are evaluated sequentially within that group so MEG winners stay consistent with `getFlag()`. Variation-shown impressions from one `getFlags()` call are queued and flushed together.

  ```kotlin
  // Kotlin — Wingify (recommended)
  val flags = wingifyClient.getFlags(arrayOf("checkout", "pricing"), context)

  val checkout = flags.get("checkout")
  if (checkout.isEnabled()) {
      val theme = checkout.getVariable("theme", "light") as String
  }

  // Walk every evaluated flag
  val iterator = flags.iterator()
  while (iterator.hasNext()) {
      val (key, flag) = iterator.next()
      if (flag.isEnabled()) {
          // apply flag for `key`
      }
  }

  // Evaluate every flag from settings
  val allFlags = wingifyClient.getFlags(null, context)

  // Kotlin — VWO (legacy)
  val vwoFlags = vwoClient.getFlags(arrayOf("checkout", "pricing"), context)
  val vwoCheckout = vwoFlags.get("checkout")
  ```

  ```java
  // Java — Wingify (recommended)
  FlagCollection flags = wingifyClient.getFlags(new String[] {"checkout", "pricing"}, context);

  GetFlag checkout = flags.get("checkout");
  if (checkout.isEnabled()) {
      String theme = (String) checkout.getVariable("theme", "light");
  }

  java.util.Iterator<Map.Entry<String, GetFlag>> iterator = flags.iterator();
  while (iterator.hasNext()) {
      Map.Entry<String, GetFlag> entry = iterator.next();
      if (entry.getValue().isEnabled()) {
          // apply flag for entry.getKey()
      }
  }

  FlagCollection allFlags = wingifyClient.getFlags(null, context);

  // Java — VWO (legacy)
  FlagCollection vwoFlags = vwoClient.getFlags(new String[] {"checkout", "pricing"}, context);
  GetFlag vwoCheckout = vwoFlags.get("checkout");
  ```

### Changed

- Improved force users handing on Rollout, when using both Force On and Force Off together.

## [1.70.0] - 2026-09-03

### Added

- Added Force Users support for Rollout and Personalize rules. Users forced on receive the rule experience regardless of audience targeting or traffic percentage. Users forced off (`not` in `whitelistedSegments`) are excluded from that rule and do not fall through to audience or traffic.

## [1.65.0] - 2026-08-26

### Added

- SDK init options (`initConfig`) are now sent on the usage stats event so the app dashboard can read them.

## [1.62.0] - 2026-08-14

### Added

- The SDK now sends sampled internal usage and debug events to VWO servers to reduce unnecessary network traffic.

## [1.57.0] - 2026-08-07

### Added

- Added `shouldTriggerIntegrationCallbackAlways` option to `WingifyInitOptions` / `VWOInitOptions`. When set to `true`, the integration callback is triggered on **every** `getFlag()` call — including early-exit paths such as holdout groups, stored decisions, and feature-not-found cases — rather than only during a full live evaluation.

  The integration hook payload is now guaranteed to have a consistent shape regardless of which code path produced the decision. Missing keys (e.g. `rolloutId`, `experimentKey`, `customVariables`) are back-filled with sensible defaults so callback consumers can rely on a fixed set of fields.

  ```kotlin
  // Kotlin — Wingify (recommended)
  val initOptions = WingifyInitOptions()
  initOptions.sdkKey = SDK_KEY
  initOptions.accountId = ACCOUNT_ID
  initOptions.shouldTriggerIntegrationCallbackAlways = true

  // Kotlin — VWO (legacy)
  val vwoInitOptions = VWOInitOptions()
  vwoInitOptions.sdkKey = SDK_KEY
  vwoInitOptions.accountId = ACCOUNT_ID
  vwoInitOptions.shouldTriggerIntegrationCallbackAlways = true
  ```

  ```java
  // Java — Wingify (recommended)
  WingifyInitOptions initOptions = new WingifyInitOptions();
  initOptions.setSdkKey(SDK_KEY);
  initOptions.setAccountId(ACCOUNT_ID);
  initOptions.setShouldTriggerIntegrationCallbackAlways(true);

  // Java — VWO (legacy)
  VWOInitOptions vwoInitOptions = new VWOInitOptions();
  vwoInitOptions.setSdkKey(SDK_KEY);
  vwoInitOptions.setAccountId(ACCOUNT_ID);
  vwoInitOptions.setShouldTriggerIntegrationCallbackAlways(true);
  ```
### Fixed

- Restored logger `prefix` support on Android. The `prefix` init option is now applied to log messages.

## [1.55.0] - 2026-06-09

### Added

- Added user tracking support: sends a `vwo_feTrackUsage` event when user tracking is enabled for the account and no variation-shown impression was dispatched for the evaluation.

## [1.50.1] - 2026-06-09

### Fixed

- Updated proguard rules for Hybrid SDKs

## [1.50.0] - 2026-05-29

This release introduces Wingify as the primary SDK branding and package namespace, while keeping existing VWO integrations fully supported.

Both Maven coordinates ship the **same library binary** at the same version — pick one; do not add both:

| Coordinate | Public API |
| --- | --- |
| `com.wingify.sdk:wingify-fme-android-sdk` | `com.wingify.*` (recommended for new apps) |
| `com.vwo.sdk:vwo-fme-android-sdk` | `com.vwo.*` (legacy, deprecated) |

For a full migration guide, see [MIGRATE.md](MIGRATE.md).

### Added

- **Wingify public API** — use `Wingify`, `WingifyInitOptions`, and `WingifyUserContext` from the `com.wingify` package as the recommended entry point for new integrations.
- **Wingify Maven coordinate** — `com.wingify.sdk:wingify-fme-android-sdk` publishes the same AAR as the legacy VWO artifact.

  ```kotlin
  // Kotlin
  import com.wingify.Wingify
  import com.wingify.Wingify.init
  import com.wingify.interfaces.IWingifyInitCallback
  import com.wingify.models.user.WingifyInitOptions
  import com.wingify.models.user.WingifyUserContext
  import com.wingify.models.user.GetFlag

  val options = WingifyInitOptions()
  options.accountId = ""
  options.sdkKey = ""

  init(options, object : IWingifyInitCallback {
      override fun wingifyInitSuccess(wingifyClient: Wingify, message: String) {
          val context = WingifyUserContext()
          context.id = "user-123"

          val flag: GetFlag = wingifyClient.getFlag("feature-key", context)
      }

      override fun wingifyInitFailed(message: String) {
          // Initialization failed
      }
  })
  ```

  ```java
  // Java
  import com.wingify.Wingify;
  import com.wingify.Wingify.init;
  import com.wingify.interfaces.IWingifyInitCallback;
  import com.wingify.models.user.GetFlag;
  import com.wingify.models.user.WingifyInitOptions;
  import com.wingify.models.user.WingifyUserContext;

  WingifyInitOptions options = new WingifyInitOptions();
  options.setAccountId(123456);
  options.setSdkKey("");

  init(options, new IWingifyInitCallback() {
      @Override
      public void wingifyInitSuccess(@NonNull Wingify wingifyClient, @NonNull String message) {
          WingifyUserContext context = new WingifyUserContext();
          context.setId("user-123");

          GetFlag flag = wingifyClient.getFlag("feature-key", context);
      }

      @Override
      public void wingifyInitFailed(@NonNull String message) {
          // Initialization failed
      }
  });
  ```

### Changed

- The SDK implementation now lives under the `com.wingify` package.
- Log messages and documentation have been updated to reflect Wingify branding.
- When initialized through `Wingify`, settings and events use Wingify hosts (`edge.wingify.net`, `collect.wingify.net`) and the Logcat tag `Wingify-FME-Android`.
- No breaking changes for existing integrations — server event names, payload keys, and runtime behavior remain compatible with the VWO platform.

### Deprecated

The following VWO classes in `com.vwo` are deprecated but continue to work without modification:

| Deprecated (still supported) | Use instead |
| --- | --- |
| `com.vwo.VWO` | `com.wingify.Wingify` |
| `com.vwo.models.user.VWOInitOptions` | `com.wingify.models.user.WingifyInitOptions` |
| `com.vwo.models.user.VWOUserContext` | `com.wingify.models.user.WingifyUserContext` |
| `com.vwo.interfaces.IVwoInitCallback` | `com.wingify.interfaces.IWingifyInitCallback` |
| `com.vwo.interfaces.IVwoListener` | `com.wingify.interfaces.IWingifyListener` |
| `com.vwo.interfaces.logger.LogTransport` | `com.wingify.interfaces.logger.LogTransport` |
| `com.vwo.interfaces.integration.IntegrationCallback` | `com.wingify.interfaces.integration.IntegrationCallback` |
| `com.vwo.packages.storage.Connector` | `com.wingify.packages.storage.Connector` |

Existing code does not need to change immediately. We recommend adopting the Wingify API for new projects and migrating when convenient:

```kotlin
// Still supported — no action required today
import com.vwo.VWO
import com.vwo.interfaces.IVwoInitCallback
import com.vwo.models.user.VWOInitOptions
import com.vwo.models.user.VWOUserContext

val options = VWOInitOptions()
options.accountId = 123456
options.sdkKey = "32-alpha-numeric-sdk-key"

VWO.init(options, object : IVwoInitCallback {
    override fun vwoInitSuccess(vwo: VWO, message: String) {
        val context = VWOUserContext()
        context.id = "user-123"

        vwo.getFlag("feature-key", context)
    }

    override fun vwoInitFailed(message: String) {
        // Initialization failed
    }
})
```

**Migration tip:** Replace `VWO` → `Wingify`, `VWOInitOptions` → `WingifyInitOptions`, `VWOUserContext` → `WingifyUserContext`, init callbacks to `wingifyInitSuccess` / `wingifyInitFailed`, and update imports from `com.vwo.*` to `com.wingify.*`. Method signatures and SDK behavior are unchanged.

## [1.14.0] - 2026-04-18

### Fixed

- Improve settings parsing ability, don't store invalid setting received from server.
- Bugfix: `batch-events-v2` network calls not respecting the passed `gateway` url.
- Platform type not being sent in network calls.

## [1.13.1] - 2026-04-15

### Fixed

- Decision expiry time not being set when configured in init options.

## [1.13.0] - 2026-03-11

### Added

- Added support for custom bucketing logic to ensure consistent decisioning across sessions.

  Set `bucketingSeed` on `VWOUserContext` to ensure different users sharing the same seed always receive the same variation.

  ```kotlin
  // Kotlin — household-level consistency
  val context1 = VWOUserContext().apply {
      id = "user_alice"
      bucketingSeed = "household-123"
  }
  val context2 = VWOUserContext().apply {
      id = "user_bob"
      bucketingSeed = "household-123"
  }
  // alice and bob will receive the same variation
  ```

  ```java
  // Java — household-level consistency
  VWOUserContext context1 = new VWOUserContext();
  context1.setId("user_alice");
  context1.setBucketingSeed("household-123");

  VWOUserContext context2 = new VWOUserContext();
  context2.setId("user_bob");
  context2.setBucketingSeed("household-123");
  // alice and bob will receive the same variation
  ```

## [1.12.0] - 2026-03-04

### Added

- Introduced holdout group support for feature flags and events, including holdout settings in the configuration, SDK-side holdout evaluation, and exclusion of users in holdout groups from feature rollouts and experiments.

## [1.11.4] - 2026-02-27

### Fixed

- Improved decision caching logic to ensure rollout expirations are respected in single-rollout configurations.

## [1.11.3] - 2026-02-25

### Added

- Decision Expiry Support: Introduced `cachedDecisionExpiryTime` in `VWOInitOptions` to allow time-based invalidation of stored decisions.

## [1.11.2] - 2026-02-23

### Added

- Fetch settings parallelly even when cache is not expired
- Fixed a bug that prevented Hybrid SDKs to send initialization event

## [1.11.1] - 2026-02-09

### Fixed

- Fixed an issue where the VWO.init() method was stripped or missing from production builds.

## [1.11.0] - 2026-01-29

### Added

- Multi-instance / multi-account for different credentials within a single application

## [1.10.4] - 2026-01-15

### Changed

- When invalid credentials entered, do not retry API calls

## [1.10.3] - 2025-11-27

### Fixed

- Fixed issue where `getVariable()` and `getVariables()` returned fallback/empty values when
  fetching user data from storage for rollout rule.

## [1.10.2] - 2025-11-27

### Added

- Enhanced Logging capabilities at VWO by sending `vwo_sdkDebug` event with additional debug
  properties.

## [1.10.1] - 2025-10-28

### Changed

- Commit reverted for v1.10.0(logging capabilities)

## [1.9.2] - 2025-10-01

### Added

- Bugfix for user count not increasing on dashboard

## [1.9.1] - 2025-09-20

### Added

- Bugfix and handling crashes when `VWO.init` is called multiple times

## [1.9.0] - 2025-09-10

### Added

- Support to use Device ID if `context.id` is not available

```java
// Java
VWOUserContext context = new VWOUserContext();
context.

setId(""); // Empty ID to trigger device ID fallback
context.

setShouldUseDeviceIdAsUserId(true); // Use device ID as user ID
```

- Add support for user aliasing (will work after gateway has been setup)

```java
// Java
VWOInitOptions options = new VWOInitOptions();
options.isAliasingEnabled =true;

VWOUserContext context = new VWOUserContext();
context.id ="temp_id";
        VWO.

setAlias(context, "user_alias");
```

## [1.8.0] - 2025-08-29

### Added

- Attribute Support: Use custom variables in pre/post-segmentation.

### Changed

- Updated SDK's usage data upload logic to aggregate in single account

[1.7.0] - 2025-08-05

- Added support for sending a one-time SDK initialization event to VWO server as part of
  health-check milestones.

## [1.6.4] - 2025-07-25

### Added

- Send the SDK name and version in the events and batching call to VWO as query parameters.

## [1.6.3] - 2025-06-24

### Added

- Send the SDK name and version in the settings call to VWO as query parameters.

## [1.6.2] - 2025-06-20

### Changed

- Optimized application size by 61% via dependency minimization
- Gradle updated for Maven Central publishing

## [1.6.1] - 2025-05-28

### Changed

- Refactored code to enhance testability

## [1.6.0] - 2025-05-07

### Added

- Added the ability to collect usage data to help guide future enhancements and debugging.

### Changed

- Improved the README for better clarity.
- Code refactored for syntax consistency with other SDKs.

### Fixed

- Resolved an issue where error logs were generated when no flags were present in settings.
- Corrected an error that occurred when retrieving flag values during polling.

## [1.4.1] - 2025-04-02

### Changed

- Increased retry attempts and enhanced retry logging

### Fixed

- ProGuard configuration updated for storage connector

## [1.4.0] - 2025-03-11

### Added

- Added support to use DACDN as Gateway substitute
- Added delay while retrying failed API calls

## [1.3.1] - 2025-03-06

### Added

- Added support for error message uploading

## [1.3.0] - 2025-02-14

### Added

- Added support for FME-MI sdk linking
- added support to use salt for bucketing if provided in the rule.

### Changed

- Changed setAttribute to send map instead of key-value pair

## [1.2.0] - 2025-01-30

### Added

- Batch upload support added for optimized data transfer.

## [1.1.1] - 2025-01-10

### Changed

- Addressed security vulnerabilities by updating dependencies.

## [1.1.0] - 2025-01-03

### Added

- The SDK now supports storing impression events while the device is offline, ensuring no data loss.
  These events are batched and seamlessly synchronized with VWO servers once the device reconnects
  to the internet.

### Changed

- Optimized the MEG rules engine for faster processing.

## [1.0.1] - 2024-12-19

### Added

- Added support for changing SDK name and SDK version in hybrid(React-native and Flutter) SDKs.

## [1.0.0] - 2024-11-11

### Added

- Added support for Personalise rules within `Mutually Exclusive Groups`.
- Settings cache: Cached settings will be used till it expires. Client can set the expiry time of
  cache.
- Storage support: Built-in local storage will be used by default if client doesn't provide their
  own. Client’s storage will be used if it is provided.
- Call backs added to avoid busy waiting for server call to complete.
- Changed variable access to method access for Flag - setIsEnabled & isEnabled

## [0.1.0] - 2024-07-31

### Added

- First release of VWO Feature Management and Experimentation capabilities.

    ```kotlin
    import com.vwo.VWO
    import com.vwo.interfaces.IVwoInitCallback
    import com.vwo.models.user.GetFlag
    import com.vwo.models.user.VWOContext
    import com.vwo.models.user.VWOInitOptions

    // Initialize VWO SDK
    val vwoInitOptions = VWOInitOptions()
    // Set SDK Key and Account ID
    vwoInitOptions.sdkKey = SDK_KEY
    vwoInitOptions.accountId = ACCOUNT_ID

    // Create VWO instance with the vwoInitOptions
    VWO.init(vwoInitOptions, object : IVwoInitCallback {
        override fun vwoInitSuccess(vwo: VWO, message: String) {
            Log.d("Vwo", "vwoInitSuccess $message")

            // Create VWOContext object
            var userContext = VWOContext()
            // Set User ID
            userContext.id = "unique_user_id"
            userContext.customVariables = mutableMapOf("key1" to 21, "key2" to 0)

            // Get the GetFlag object for the feature key and context
            featureFlag = vwo.getFlag("feature_flag_name", userContext)
            // Get the flag value
            val isFeatureFlagEnabled = featureFlag?.isEnabled

            // Get the variable value for the given variable key and default value
            val variable1 = featureFlag.getVariable("feature_flag_variable1", "default-value1")

            // Track the event for the given event name and context
            val properties = mutableMapOf<String, Any>("cartvalue" to 10)
            vwo.trackEvent("vwoevent", userContext, properties)

            // send attributes data
            vwo.setAttribute("attribute-name", "attribute-value1", userContext)
        }

        override fun vwoInitFailed(message: String) {
            Log.d("Vwo", "vwoInitFailed: $message")
        }
    })
    ```

- **Error handling**

    - Gracefully handle any kind of error - TypeError, NetworkError, etc.
