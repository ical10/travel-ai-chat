# Trivago MCP Contract Fix Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix `TravelAgent`'s direct MCP accommodation search to match the current Trivago MCP tool contract — call city search directly with query arguments (no removed suggestions tool), drop the unsupported `radius` argument from radius search, and parse the `output` JSON-string field shared by both search results.

**Architecture:** Widen `searchAccommodationsDirect` visibility to package-private (matching `extractResultData`/`reorderByRanking`) for direct unit testing, delete the removed-tool suggestions branch in favor of a direct `trivago-accommodation-search` call with `query`/`arrival`/`departure`/`adults`/`rooms`, remove the unsupported `radius` argument from the existing radius-search call, and replace the `accommodations`-list read with `output`-string JSON parsing shared by both search branches, falling back to the existing safe empty list on invalid output.

**Tech Stack:** Java 21, Spring AI `ChatClient`, MCP Java SDK (`McpSyncClient`/`McpSchema`), Jackson `ObjectMapper`, JUnit 5, Mockito, AssertJ.

---

- **Date**: 2026-08-16
- **Scope**: `backend/src/main/java/com/travelai/service/TravelAgent.java`, `backend/src/test/java/com/travelai/service/TravelAgentTest.java`
- **Out of scope**: any other file, dependency, or abstraction. No commit requested — leave changes uncommitted.

## Problem

`searchAccommodationsDirect` (TravelAgent.java:167-295) calls the removed tool
`trivago-search-suggestions` for city search, catches the resulting exception, and
silently returns an empty accommodation list with HTTP 200. The current
`trivago-accommodation-search` tool accepts `query`, `arrival`, `departure`, `adults`,
`rooms` directly — no suggestion/location-id lookup is needed. Both
`trivago-accommodation-search` and `trivago-accommodation-radius-search` now return
structured content shaped `{ "output": "<JSON accommodation array>", "system_message": "..." }`,
i.e. the accommodation array is a JSON **string** under `output`, not a `List` under
an `accommodations` key.

## Required visibility change (minimal, matches existing convention)

`searchAccommodationsDirect` is currently `private`. `extractResultData` and
`reorderByRanking` are already package-private specifically so tests can call them
directly without going through `chat()`. Apply the same convention: change
`searchAccommodationsDirect` from `private` to package-private (drop the `private`
modifier, keep `@SuppressWarnings("unchecked")`). This is a visibility change only,
not a new abstraction.

## RED: test additions in `TravelAgentTest`

Add a new `@Nested class SearchAccommodationsDirect` (sibling of `ExtractResultData`,
after it, before `ExtractPreferences`). The existing `@Mock ChatClient.Builder builder`,
`@Mock ChatClient chatClient`, `@Mock ChatClient.ChatClientRequestSpec requestSpec`,
`@Mock ChatClient.CallResponseSpec callResponse` fields are already declared and
currently unused — use them here. Recall from `setUp()`: `builder.build()` always
returns the same `chatClient` mock, so mocking `chatClient` mocks both
`TravelAgent.extractionClient` and `TravelAgent.chatClient` internally — sufficient
for these tests since only the params-extraction LLM call is exercised.

Add this shared helper inside the nested class (or as a private method in the nested
class) to stub the LLM param-extraction call:

```java
private void stubParams(String json) {
  when(chatClient.prompt()).thenReturn(requestSpec);
  when(requestSpec.system(anyString())).thenReturn(requestSpec);
  when(requestSpec.user(anyString())).thenReturn(requestSpec);
  when(requestSpec.call()).thenReturn(callResponse);
  when(callResponse.content()).thenReturn(json);
}
```

Test 1 — direct city-search arguments, no suggestions call:

```java
@Test
void citySearchCallsAccommodationSearchDirectlyWithoutSuggestions() {
  stubParams(
      "{\"query\":\"Paris\",\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\","
          + "\"adults\":2,\"rooms\":1}");

  McpSchema.CallToolResult result = mock(McpSchema.CallToolResult.class);
  when(result.structuredContent())
      .thenReturn(
          Map.of(
              "output",
              "[{\"accommodation_id\":\"A\",\"accommodation_name\":\"Hotel Paris\"}]",
              "system_message",
              "ok"));
  when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(result);

  List<Map<String, Object>> accommodations =
      travelAgent.searchAccommodationsDirect("find me a hotel in Paris");

  ArgumentCaptor<McpSchema.CallToolRequest> captor =
      ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
  verify(mcpClient, times(1)).callTool(captor.capture());
  McpSchema.CallToolRequest request = captor.getValue();
  assertThat(request.name()).isEqualTo("trivago-accommodation-search");
  assertThat(request.arguments())
      .containsEntry("query", "Paris")
      .containsEntry("arrival", "2099-04-10")
      .containsEntry("departure", "2099-04-12")
      .containsEntry("adults", 2)
      .containsEntry("rooms", 1);
  assertThat(request.arguments()).doesNotContainKeys("ns", "id");

  assertThat(accommodations).hasSize(1);
  assertThat(accommodations.get(0).get("accommodation_id")).isEqualTo("A");
}
```

Add the imports this test needs if not already present: `org.mockito.ArgumentCaptor`,
`static org.mockito.ArgumentMatchers.any`, `static org.mockito.Mockito.verify`,
`static org.mockito.Mockito.times`.

Test 2 — radius search still used for landmark/lat-lng, and shares the same `output`
parsing path:

```java
@Test
void radiusSearchParsesOutputArray() {
  stubParams(
      "{\"query\":\"Eiffel Tower\",\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\","
          + "\"adults\":2,\"rooms\":1,\"latitude\":48.8584,\"longitude\":2.2945}");

  McpSchema.CallToolResult result = mock(McpSchema.CallToolResult.class);
  when(result.structuredContent())
      .thenReturn(
          Map.of(
              "output",
              "[{\"accommodation_id\":\"B\",\"accommodation_name\":\"Beach Resort Bali\"}]",
              "system_message",
              "ok"));
  when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(result);

  List<Map<String, Object>> accommodations =
      travelAgent.searchAccommodationsDirect("hotels near the Eiffel Tower");

  ArgumentCaptor<McpSchema.CallToolRequest> captor =
      ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
  verify(mcpClient, times(1)).callTool(captor.capture());
  assertThat(captor.getValue().name()).isEqualTo("trivago-accommodation-radius-search");
  assertThat(captor.getValue().arguments()).doesNotContainKey("radius");

  assertThat(accommodations).hasSize(1);
  assertThat(accommodations.get(0).get("accommodation_id")).isEqualTo("B");
}
```

Test 3 — invalid/missing `output` falls back to the existing safe empty list:

```java
@Test
void invalidOutputReturnsEmptyList() {
  stubParams(
      "{\"query\":\"Paris\",\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\","
          + "\"adults\":2,\"rooms\":1}");

  McpSchema.CallToolResult result = mock(McpSchema.CallToolResult.class);
  when(result.structuredContent())
      .thenReturn(Map.of("output", "not valid json", "system_message", "ok"));
  when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(result);

  List<Map<String, Object>> accommodations =
      travelAgent.searchAccommodationsDirect("find me a hotel in Paris");

  assertThat(accommodations).isEmpty();
}
```

## Focused RED command

Run only the new nested class (expected to fail to compile / fail assertions against
current production code):

```bash
cd backend && ./gradlew test --tests "com.travelai.service.TravelAgentTest\$SearchAccommodationsDirect"
```

## GREEN: minimal edits in `TravelAgent.searchAccommodationsDirect` and the shared parser path

In `searchAccommodationsDirect` (TravelAgent.java:166-295):

1. Drop `private` from the method signature (line 167) → package-private, matching
   `extractResultData`/`reorderByRanking`.
2. Remove the unsupported `radius` argument from the existing radius-search branch:
   delete `radiusArgs.put("radius", 5000);` (current line 227) from the `radiusArgs`
   map — the current MCP contract for `trivago-accommodation-radius-search` has no
   `radius` parameter. Leave `latitude`, `longitude`, `arrival`, `departure`, `adults`,
   `rooms` as-is (current lines 224-231, minus the `radius` line).
3. Delete the Step 2b suggestions branch (current lines 238-263: the
   `trivago-search-suggestions` call, `suggestData`/`suggestions`/`bestSuggestion`/
   `ns`/`id` extraction, and their log lines). Replace with a direct call to
   `trivago-accommodation-search` using `query`, `arrival`, `departure`, `adults`,
   `rooms` — the same params already extracted earlier in the method (no `ns`/`id`).
   Reuse the existing `searchArgs` map pattern (see current lines 266-277), e.g.:

   ```java
   } else {
     // City search — call accommodation search directly with query
     Map<String, Object> searchArgs = new HashMap<>();
     searchArgs.put("query", query);
     searchArgs.put("arrival", arrival);
     searchArgs.put("departure", departure);
     searchArgs.put("adults", adults);
     searchArgs.put("rooms", rooms);

     McpSchema.CallToolResult searchResult =
         mcpClient.callTool(
             new McpSchema.CallToolRequest("trivago-accommodation-search", searchArgs));
     searchData = extractResultData(searchResult);
   }
   ```

4. Replace the final accommodation extraction (current lines 280-289, which reads
   `searchData.get("accommodations")` as a `List`) with logic that reads
   `searchData.get("output")` as a JSON **string** and parses it into
   `List<Map<String, Object>>` via `objectMapper.readValue(output, new TypeReference<>() {})`.
   This is the shared path for both the city-search and radius-search branches (both
   assign into `searchData` before reaching this point — do not duplicate parsing per
   branch). On missing/blank `output`, non-string `output`, or a JSON parse failure,
   fall through to the existing outer `catch (Exception e)` safe-empty-list behavior
   (log a warning and return `List.of()`) — do not add a second, different fallback
   path. Example:

   ```java
   Object output = searchData.get("output");
   if (!(output instanceof String outputJson) || outputJson.isBlank()) {
     log.warn("No output field in MCP search result");
     return List.of();
   }
   List<Map<String, Object>> accommodations =
       objectMapper.readValue(outputJson, new TypeReference<>() {});
   log.info("Accommodations: {} items", accommodations.size());
   return accommodations;
   ```

   Note: `objectMapper.readValue` throwing on malformed JSON is already caught by the
   method's existing outer `try/catch (Exception e)` (current lines 168/291-294) —
   keep that catch block unchanged so Test 3 (invalid `output`) passes without new
   error handling.

Do not touch `extractResultData` itself — it already correctly returns the raw
`structuredContent` map (containing `output`/`system_message`) or parses text content
into a map; the new `output`-string parsing happens in `searchAccommodationsDirect`
after calling `extractResultData`, not inside it.

## Focused GREEN command

```bash
cd backend && ./gradlew test --tests "com.travelai.service.TravelAgentTest\$SearchAccommodationsDirect"
```

## Full backend test command

```bash
cd backend && ./gradlew test
```

No commit is requested — leave the working tree as-is after tests pass.
