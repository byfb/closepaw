# LLM Integration

> LLM clients, model catalog, streaming, and retry infrastructure.
> Last updated: 2026-12-26 (Codex catalog and Fast mode)

## Overview

Multiple LLM backends through a unified `LLMClient` abstract class, with streaming and non-streaming support. Catalog-driven: models defined in `assets/llm_models.json`, `LLMClientFactory` creates/reuses the correct client based on model name.

---

## LLMClient

> See: `llm/LLMClient.kt`

Abstract base class. Uses OpenAI Responses API types as input, custom `LLMStreamEvent` for output.

- `chatWithTools(systemPrompt, inputItems, tools, model)` → `ResponsesResult`
- `chatWithToolsStreaming(...)` → `Flow<LLMStreamEvent>`

**Stream events:** `Created(responseId)`, `TextDelta(delta)`, `ToolCallDone(toolCall)`, `Completed`, `Failed(error)`.

**Result types:** `ResponsesResult(textContent, toolCalls, responseId)`, `LLMToolCall(callId, name, arguments)`.

**Exceptions:** `RateLimitException(message, retryAfterMs?)` (429), `TransientException(message, cause?)` (timeout, 5xx).

Constants: `MAX_RETRIES = 5`, backoff 1s → 60s with 2× multiplier.

---

## Implementations

### OpenAIResponseClient

> See: `llm/OpenAIResponseClient.kt`

Cloud client using OpenAI Responses API with native function calling. Non-streaming via `CloudLlmRetry.executeWithRetry()`; streaming via `streamWithRetry()`. Errors classified via `OpenAIErrorClassifier`. The streaming path holds the active `StreamResponse` in an `AtomicReference<AutoCloseable>` and closes it from `awaitClose` so flow cancellation stops an in-flight network read (mirrors the pattern below).

### ChatCompletionClient

> See: `llm/ChatCompletionClient.kt`

Cloud client using Chat Completions API. Works with any OpenAI-compatible endpoint (OTHER user-configured base URL, vLLM, LM Studio, self-hosted). Converts types via `ChatCompletionInterop`. Tool call deltas accumulated incrementally by index. Like `OpenAIResponseClient`, holds the active stream in an `AtomicReference<AutoCloseable>` and cancels it on flow close.

### CodexResponseClient

> See: `llm/CodexResponseClient.kt`

Cloud client for OAuth users, targeting `chatgpt.com/backend-api/codex/responses`. OAuth access tokens lack platform API scopes, so they cannot use `api.openai.com`. Uses raw OkHttp + manual SSE parsing via `CodexRequestBuilder` (JSON serialization) and `CodexSseParser` (SSE parsing with parallel-safe `ToolCallAccumulator`). Routed by `LLMClientFactory` when `entry.provider == OPENAI_CODEX`. Constructor takes a `suspend () -> CodexHeaders` supplier; every request reads fresh `accessToken`/`chatgptAccountId`/`email` from `AuthStore.codexHeaders(provider)` so account switches and token rotations work without invalidating the cached client. The active OkHttp `Call` is stored in an `AtomicReference` and cancelled from `awaitClose`.

Wire format note: Codex requires wrapped content arrays where user messages use `"type": "input_text"` and assistant messages use `"type": "output_text"` (not `input_text` — the API rejects it with HTTP 400).

All three streaming clients skip the `StringBuilder` text accumulator and the tool-call echo list when `LlmLogger.isVerboseEnabled` is `false` — those buffers exist only to feed `LlmLogger.logOutput()`, which returns immediately in release builds.

### ChatCompletionInterop

> See: `llm/ChatCompletionInterop.kt`

Converts between Responses API and Chat Completions API types. Groups adjacent function calls into a single assistant message (Chat API requirement). Handles multimodal content.

### LFMLLMClient

> See: `llm/LFMLLMClient.kt`

On-device inference using LiquidAI Leap SDK. No network after model download. Model state: `NotLoaded → Downloading(progress) → Loading → Ready` or `Error`. Thread-safe via `Mutex`.

Config: `LocalLLMConfig(modelSlug = "LFM2.5-1.2B-Instruct", quantizationSlug = "Q4_K_M")`.

---

## Model Catalog

> See: `llm/ModelCatalog.kt`

Catalog-driven model resolution from `assets/llm_models.json`.

**ModelEntry**: `name` (stable ID), `displayName`, `provider: LLMProvider`, `api: ApiType`, `modelId` (sent to API), optional `baseUrl`/`apiKeyEnv` overrides, `supportsVision`.

The bundled catalog provides API-key defaults. ChatGPT sign-in shows only the visible models returned by the signed-in account's Codex catalog. A retired ChatGPT selection resolves to the same wire model if still available, otherwise to the first available ChatGPT model.

**LLMProvider** (flat enum, mode encoded per entry):
- `OPENAI_API` (mode=ApiKey, default key: `OPENAI_API_KEY`)
- `OPENAI_CODEX` (mode=OAuth, target: `chatgpt.com/backend-api/codex/responses`)
- `OTHER` (mode=ApiKey, user-supplied base URL via `AppSettingsState.otherBaseUrl`; no hardcoded default)
- `LOCAL_LFM` (mode=Local, on-device LFMLLMClient)

`provider.mode: AuthMode` accessor drives the UI's three-tab grouping (OAuth / API Key / Local). The split between `OPENAI_API` and `OPENAI_CODEX` is what lets the factory route purely on provider — no `__AUTH_METHOD_OPENAI` signal key, no `isOAuth` sniff.

**ApiType**: `RESPONSE` (→ OpenAIResponseClient), `CHAT` (→ ChatCompletionClient).

**ModelCatalog**: `resolve(name)`, `resolveOrNull(name)`, `all()`, `names()`, `withBaseUrlOverrides(overrides)`. Thread-safe after construction.

### ModelCatalogRepository + dynamic discovery

> See: `llm/ModelCatalogRepository.kt`, `llm/ModelDiscovery.kt`, `llm/ModelDiscoveryCache.kt`, `ui/settings/ModelPicker.kt`, `ui/settings/LlmAuthDiscoveryUi.kt`

App-singleton (`ModelCatalogRepositoryHolder`) exposing `StateFlow<ModelCatalog>` so Compose recomposes when the merged catalog changes. Merge order:

1. Seed entries from `assets/llm_models.json`.
2. Synthesized `other-custom` row (when `otherBaseUrl` + `otherModelId` both valid).
3. Discovered entries from `ModelDiscoveryCache`, scoped by current effective baseUrl per provider — stale cache entries for the OLD `otherBaseUrl` are hidden so the user can't accidentally send a fresh key to the wrong endpoint.

`refresh(provider, key, baseUrl)` supports OpenAI API and Other via `GET {baseUrl}/models`. Built-in providers use fixed URLs. Other passes the validated live URL to avoid a settings-debounce race.

`refreshCodex()` obtains current OAuth headers from `AuthStore.codexHeaders` and queries `https://chatgpt.com/backend-api/codex/models` with the account header when present. The `client_version` query parameter follows [Codex CLI 0.180.0](https://learn.chatgpt.com/docs/changelog). This lets eligible accounts select `gpt-6.3-astra` in **Settings → LLM & Authentication → Sign In**. Refreshing preserves any still-available selection.

The cache key includes the account and client version. Automatic refresh reuses a matching list for up to one hour. Manual refresh always queries the server. The picker reads `slug`, `visibility`, `context_window`, and `input_modalities` from each model and shows only visible entries. API-key model discovery uses the public [OpenAI Models API](https://developers.openai.com/api/reference/resources/models/methods/list).

Discovery filters explicitly unsupported tool-calling and non-chat models. Entries use `"{provider.name.lowercase()}:{modelId}"` catalog keys. The compact disk cache preserves API routing and reasoning capabilities across restarts. Refresh is single-flight per provider, runs network/cache work on IO, propagates cancellation, and preserves the previous list on network errors or empty/unrecognized responses. Results for a superseded Other URL are ignored.

All cloud providers share `SearchableGroupedModelPicker`: searchable choices, vendor grouping for multiple groups, and no extra header for a single group. Seed/discovered aliases produce one visible choice while preserving the selected catalog key. A refresh button shows progress and an inline failure; API providers require a key, Other also requires a valid URL, and Codex requires sign-in. Selecting a discovered Other model is not overwritten by the custom-model auto-selection rule.

### Fast mode

The [Fast switch](https://learn.chatgpt.com/docs/developer-commands#toggle-fast-mode-with-fast) appears for signed-in ChatGPT models that advertise a Fast tier. It defaults off and may increase quota usage. The picker and client use the same account-scoped catalog. The client sends the tier ID from `service_tiers` (usually `priority`) in `service_tier`. Older catalogs that only list `fast` in `additional_speed_tiers` use `priority`. An explicit empty tier list disables the option.

Fast is saved separately for each model. New text and GPT-Live worker sessions snapshot the choice alongside reasoning effort. Restored sessions recheck tier support. Standard requests and requests routed to a replacement model omit `service_tier`.

### Reasoning effort

`ModelReasoning` uses discovered capability metadata: Codex `supported_reasoning_levels[].effort` and compatible endpoints' `supported_reasoning_efforts`. Explicit metadata overrides fallback choices, including an empty list. OpenAI's public model list does not advertise efforts, so documented OpenAI reasoning families have fallback options. The model picker overlays refreshed capabilities onto existing seed aliases.

Settings store a separate effort per catalog key. **Default** removes the override and omits the API parameter. Unsupported saved values also fall back to the provider default. The selected value is copied into `SessionConfig` and checkpoint snapshots; subagents inherit the session's setting. Responses/Codex send `reasoning: {effort: ...}`; standard Chat Completions sends `reasoning_effort`. Both streaming and non-streaming requests share these builders. See [OpenAI reasoning](https://developers.openai.com/api/docs/guides/reasoning).

---

## LLMClientFactory

> See: `llm/LLMClientFactory.kt`

Creates `LLMClient` instances from model names. Constructor takes the catalog, an `AuthStore` (single credential source), and a base-URL override map. Cached as `ConcurrentHashMap<modelName, Entry(generation, client)>` — atomic `compute()` for lookup+rebuild guarantees that a credential rotation never returns a stale client (factory consults `authStore.generation(provider)` and rebuilds when it changes). Routes purely on `entry.provider`: `OPENAI_API` (`ApiType.RESPONSE` → `OpenAIResponseClient`, `ApiType.CHAT` → `ChatCompletionClient`); `OTHER` → `ChatCompletionClient` with `authStore.requireApiKey(provider)` (OTHER additionally hard-requires non-blank `entry.baseUrl` and throws `MissingCredential(OTHER)` otherwise, so a malformed synth entry can't leak the user's key to api.openai.com); `OPENAI_CODEX` → `CodexResponseClient` with `headerSupplier = { authStore.codexHeaders(LLMProvider.OPENAI_CODEX) }`; `LOCAL_LFM` is rejected by the factory and constructed directly via `LFMLLMClient(context)` in `SessionLlmBootstrapper`. `requireApiKey` throws typed `MissingCredential` / `WrongCredentialType` errors that runtime surfaces as a startup-failure banner deep-link.

## Session Bootstrap

> See: `session/SessionLlmBootstrapper.kt`

Startup: load catalog → apply base-URL overrides → build factory with the app-scoped `AuthStore` (from `AuthStoreHolder.get(context)`) → `ensureRequiredCredentials` checks `authStore.has(provider)` for the selected main model → create client.

Fallback: if `llm_models.json` missing/malformed, uses built-in catalog (`gpt-5.5`). For local backend, returns `LFMLLMClient`.

---

## Retry Infrastructure

**CloudLlmRetry** (`llm/CloudLlmRetry.kt`): Non-streaming retry with exponential backoff (1s → 60s). Retries on `RateLimitException` and `TransientException`. Honors `retryAfterMs`.

**CloudStreamRetryRunner** (`llm/CloudStreamRetryRunner.kt`): Streaming retry. **No retry after partial output** (would produce duplicates). Same backoff policy pre-output.

**OpenAIErrorClassifier** (`llm/OpenAIErrorClassifier.kt`): Classifies raw exceptions: HTTP 429 → `RateLimitException`, timeout/5xx → `TransientException`, `UnknownHostException` → non-retryable.

---

## Supporting Files

**InsecureSslConfig** (`debug/llm/InsecureSslConfig.kt` and `release/llm/InsecureSslConfig.kt`): SSL bypass for debug builds when emulator clock is frozen (AndroidWorld eval). Debug source set has a trust-all manager + no-op certificate validation. Release source set has a no-op stub (null trust manager + null factory) plus `validateBaseUrl()` that rejects any non-HTTPS base URL override.

**LlmLogger**: Debug logging for LLM I/O. **LeapFunctionInterop**: OpenAI ↔ Leap tool schema adapters. **ChatCompletionInterop.extractStringContent**: Typed text extraction from `EasyInputMessage.Content`. **ToolParameterExtractor**: Shared tool parameter extraction from FunctionTool schema. **LocalLlmSemantics**: Declares Leap backend limitations (role dropping, random IDs, no correlation, content flattening).

---

## File Structure

```
llm/
├── LLMClient.kt              # Abstract base + stream events + result types
├── OpenAIResponseClient.kt   # OpenAI Responses API
├── CodexResponseClient.kt    # ChatGPT Codex backend (OAuth)
├── CodexRequestBuilder.kt    # Codex JSON serialization
├── CodexSseParser.kt         # Codex SSE parsing
├── ChatCompletionClient.kt   # Chat Completions API
├── ChatCompletionInterop.kt  # Type conversion
├── LFMLLMClient.kt           # Local LFM (Leap SDK)
├── LLMClientFactory.kt       # Catalog-driven client creation
├── LLMProvider.kt            # Flat provider enum + AuthMode
├── ModelCatalog.kt           # Model definitions
├── ModelCatalogRepository.kt # Seed + synth + discovered overlay
├── ModelDiscovery.kt         # {baseUrl}/models discovery
├── ModelDiscoveryCache.kt    # Cached discovery JSON
├── ModelIdValidator.kt       # ModelId rules for discovered entries
├── OtherBaseUrlValidator.kt  # OTHER baseUrl validation
├── ContextWindowClassifier.kt
├── ContextWindowExceededException.kt
├── CloudLlmRetry.kt          # Non-streaming retry
├── CloudStreamRetryPolicy.kt # Streaming retry policy
├── CloudStreamRetryRunner.kt # Streaming retry scaffold
├── OpenAIErrorClassifier.kt  # Exception classification
├── LlmLogger.kt              # Debug logging
├── LocalLLMConfig.kt         # Local model config
├── ToolParameterExtractor.kt # Shared tool param extraction
└── LeapFunctionInterop.kt    # OpenAI ↔ Leap adapters

# Build-variant source sets:
debug/llm/InsecureSslConfig.kt    # Trust-all bypass for emulator clock skew
release/llm/InsecureSslConfig.kt  # No-op stub + HTTPS-only validateBaseUrl
```

## Related Docs

- [Session](session.md) - SessionServices creates LLMClient
- [Loop](../agent/loop.md) - LLM calls during Turn execution
- [Config](../protocol/config.md) - SessionConfig with model/backend settings
- [Turn Prompt Anatomy](../agent/turn_prompt_anatomy.md) - Prompt composition
