package com.travelai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.travelai.dto.Preferences;
import com.travelai.model.SearchHistory;
import com.travelai.model.User;
import com.travelai.repository.UserRepository;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;

@ExtendWith(MockitoExtension.class)
class TravelAgentTest {
  @Mock ChatClient.Builder builder;
  @Mock ChatClient chatClient;
  @Mock McpSyncClient mcpClient;
  @Mock UserRepository userRepo;
  @Mock ChatClient.ChatClientRequestSpec requestSpec;
  @Mock ChatClient.CallResponseSpec callResponse;

  TravelAgent travelAgent;

  List<Map<String, Object>> accommodations =
      List.of(
          Map.of(
              "accommodation_id", "A",
              "accommodation_name", "Hotel Paris",
              "price_per_night", "€120",
              "review_rating", "8.5",
              "review_count", 342,
              "hotel_rating", 4,
              "distance", "0.5 km from center",
              "top_amenities", "pool, wifi, breakfast"),
          Map.of(
              "accommodation_id", "B",
              "accommodation_name", "Beach Resort Bali",
              "price_per_night", "€85",
              "review_rating", "9.1",
              "review_count", 128,
              "hotel_rating", 5,
              "distance", "beachfront",
              "top_amenities", "pool, spa, gym"),
          Map.of(
              "accommodation_id", "C",
              "accommodation_name", "Tokyo Tower Inn",
              "price_per_night", "€150",
              "review_rating", "7.8",
              "review_count", 56,
              "hotel_rating", 3,
              "distance", "1.2 km from station",
              "top_amenities", "wifi, parking"));

  @BeforeEach
  void setUp() {
    when(builder.build()).thenReturn(chatClient);
    travelAgent = new TravelAgent(builder, List.of(mcpClient), userRepo);
  }

  @Nested
  class ReorderByRanking {

    @Test
    void reorderByRankedIds() {

      List<Map<String, Object>> result =
          travelAgent.reorderByRanking(accommodations, List.of("C", "A", "B"));

      assertThat(result.get(0).get("accommodation_id")).isEqualTo("C");
      assertThat(result.get(1).get("accommodation_id")).isEqualTo("A");
      assertThat(result.get(2).get("accommodation_id")).isEqualTo("B");
    }

    @Test
    void sameOrderIfRankingIsEmpty() {
      List<Map<String, Object>> result = travelAgent.reorderByRanking(accommodations, List.of());

      assertThat(result.get(0).get("accommodation_id")).isEqualTo("A");
      assertThat(result.get(1).get("accommodation_id")).isEqualTo("B");
      assertThat(result.get(2).get("accommodation_id")).isEqualTo("C");
    }

    @Test
    void missingRankedIdsIgnored() {
      List<Map<String, Object>> result =
          travelAgent.reorderByRanking(accommodations, List.of("unknown"));

      assertThat(result.get(0).get("accommodation_id")).isEqualTo("A");
      assertThat(result.get(1).get("accommodation_id")).isEqualTo("B");
      assertThat(result.get(2).get("accommodation_id")).isEqualTo("C");
    }

    @Test
    void emptyAccommodationsReturnsEmpty() {
      List<Map<String, Object>> result = travelAgent.reorderByRanking(List.of(), List.of());

      assertThat(result.isEmpty()).isTrue();
    }
  }

  @Nested
  class BuildHotelSummary {
    @Test
    void formatsHotelData() {
      String result = travelAgent.buildHotelSummary(accommodations);
      assertThat(result).contains("Hotel Paris", "€120", "8.5/10", "4 stars");
    }

    @Test
    void emptyListReturnsEmptyString() {
      String empty = travelAgent.buildHotelSummary(List.of());
      assertThat(empty).isEmpty();
    }

    @Test
    void handleMissingFields() {
      String sparse = travelAgent.buildHotelSummary(List.of(Map.of()));
      assertThat(sparse).contains("Unknown", "?");
    }

    @Test
    void capsAtTenHotels() {
      List<Map<String, Object>> hotels = new ArrayList<>();
      int cap = 10;
      int overload = 15;
      for (int i = 0; i < overload; i++) {
        hotels.add(Map.of("accommodation_name", "Hotel " + i));
      }
      String result = travelAgent.buildHotelSummary(hotels);
      assertThat(result.lines().count()).isEqualTo(cap);
    }
  }

  @Nested
  class GetPreferences {
    @Test
    void parseStoredJson() {
      User user = new User();
      user.setPreferences("{\"budget\":150,\"style\":\"beach\"}");
      when(userRepo.findById("user-1")).thenReturn(Optional.of(user));

      Preferences result = travelAgent.getPreferences("user-1");

      assertThat(result.budget()).isEqualTo(150);
      assertThat(result.style()).isEqualTo("beach");
    }

    @Test
    void returnsEmptyWhenNoPreferences() {
      User user = new User();
      when(userRepo.findById("user-1")).thenReturn(Optional.of(user));

      Preferences result = travelAgent.getPreferences("user-1");
      assertThat(result.budget()).isNull();
      assertThat(result.style()).isNull();
      assertThat(result.roomType()).isNull();
      assertThat(result.amenities()).isNull();
    }

    @Test
    void returnsEmptyWhenUserNotFound() {
      when(userRepo.findById("unknown")).thenReturn(Optional.empty());

      Preferences result = travelAgent.getPreferences("unknown");
      assertThat(result.budget()).isNull();
      assertThat(result.style()).isNull();
      assertThat(result.roomType()).isNull();
      assertThat(result.amenities()).isNull();
    }
  }

  @Nested
  class GetSearchHistory {
    @Test
    void returnsUserHistory() {
      User user = new User();
      SearchHistory h = new SearchHistory();
      h.setQuery("Hotels in Paris");
      user.setHistory(List.of(h));
      when(userRepo.findById("user-1")).thenReturn(Optional.of(user));

      List<SearchHistory> result = travelAgent.getSearchHistory("user-1");

      assertThat(result).hasSize(1);
      assertThat(result.get(0).getQuery()).isEqualTo("Hotels in Paris");
    }

    @Test
    void returnsEmptyWhenNoHistory() {
      User user = new User();
      when(userRepo.findById("user-1")).thenReturn(Optional.of(user));

      List<SearchHistory> result = travelAgent.getSearchHistory("user-1");

      assertThat(result).isEmpty();
    }

    @Test
    void returnsEmptyWhenUserNotFound() {
      when(userRepo.findById("unknown")).thenReturn(Optional.empty());

      List<SearchHistory> result = travelAgent.getSearchHistory("unknown");

      assertThat(result).isEmpty();
    }
  }

  @Nested
  class Chat {
    @Test
    void throwsWhenUserNotFound() {
      when(userRepo.findById("unknown")).thenReturn(Optional.empty());

      assertThatThrownBy(() -> travelAgent.chat("unknown", "hello"))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @Nested
  class ExtractResultData {
    @Test
    void returnsStructuredContent() {
      McpSchema.CallToolResult result = mock(McpSchema.CallToolResult.class);
      Map<String, Object> data = Map.of("accommodations", accommodations);
      when(result.structuredContent()).thenReturn(data);

      Map<String, Object> output = travelAgent.extractResultData(result);
      assertThat(output.get("accommodations")).isEqualTo(accommodations);
    }

    @Test
    void parsesTextContent() {
      McpSchema.CallToolResult result = mock(McpSchema.CallToolResult.class);
      // structuredContent() must return null first before reaching text parsing part
      when(result.structuredContent()).thenReturn(null);
      McpSchema.TextContent text =
          new McpSchema.TextContent("{\"query\":\"Paris\",\"arrival\":\"2026-04-10\"}");
      when(result.content()).thenReturn(List.of(text));

      Map<String, Object> output = travelAgent.extractResultData(result);

      assertThat(output.get("query")).isEqualTo("Paris");
      assertThat(output.get("arrival")).isEqualTo("2026-04-10");
    }

    @Test
    void returnsEmptyMapOnInvalidJson() {
      McpSchema.CallToolResult result = mock(McpSchema.CallToolResult.class);
      when(result.structuredContent()).thenReturn(null);
      McpSchema.TextContent text = new McpSchema.TextContent("not valid json");
      when(result.content()).thenReturn(List.of(text));

      Map<String, Object> output = travelAgent.extractResultData(result);
      assertThat(output).isEmpty();
    }
  }

  @Nested
  class SearchAccommodationsDirect {
    @Test
    void citySearchCallsAccommodationSearchDirectlyWithoutSuggestions() {
      stubParams(
          "{\"query\":\"Paris\",\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\",\"adults\":2,\"rooms\":1}");
      McpSchema.CallToolResult toolResult = mock(McpSchema.CallToolResult.class);
      when(toolResult.structuredContent())
          .thenReturn(
              Map.of(
                  "output",
                  "[{\"accommodation_id\":\"A\",\"accommodation_name\":\"Hotel Paris\"}]",
                  "system_message",
                  "ok"));
      when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(toolResult);

      List<Map<String, Object>> result =
          travelAgent.searchAccommodationsDirect("Find a hotel in Paris");

      ArgumentCaptor<McpSchema.CallToolRequest> requestCaptor =
          ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
      verify(mcpClient, times(1)).callTool(requestCaptor.capture());
      McpSchema.CallToolRequest request = requestCaptor.getValue();
      assertThat(request.name()).isEqualTo("trivago-accommodation-search");
      assertThat(request.arguments())
          .containsEntry("query", "Paris")
          .containsEntry("arrival", "2099-04-10")
          .containsEntry("departure", "2099-04-12")
          .containsEntry("adults", 2)
          .containsEntry("rooms", 1)
          .doesNotContainKeys("ns", "id");
      assertThat(result).hasSize(1);
      assertThat(result.get(0).get("accommodation_id")).isEqualTo("A");
    }

    @Test
    void citySearchParsesStructuredAccommodationsArray() {
      stubParams(
          "{\"query\":\"Paris\",\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\",\"adults\":2,\"rooms\":1}");
      McpSchema.CallToolResult toolResult = mock(McpSchema.CallToolResult.class);
      when(toolResult.structuredContent())
          .thenReturn(
              Map.of(
                  "accommodations",
                  List.of(Map.of("accommodation_id", "A", "accommodation_name", "Hotel Paris")),
                  "system_message",
                  "ok"));
      when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(toolResult);

      List<Map<String, Object>> result =
          travelAgent.searchAccommodationsDirect("Find a hotel in Paris");

      assertThat(result).hasSize(1);
      assertThat(result.get(0).get("accommodation_id")).isEqualTo("A");
    }

    @Test
    void radiusSearchParsesOutputArray() {
      stubParams(
          "{\"query\":\"Eiffel Tower\",\"latitude\":48.8584,\"longitude\":2.2945,"
              + "\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\",\"adults\":2,\"rooms\":1}");
      McpSchema.CallToolResult toolResult = mock(McpSchema.CallToolResult.class);
      when(toolResult.structuredContent())
          .thenReturn(
              Map.of(
                  "output",
                  "[{\"accommodation_id\":\"B\"}]",
                  "system_message",
                  "ok"));
      when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(toolResult);

      List<Map<String, Object>> result =
          travelAgent.searchAccommodationsDirect("Find a hotel near the Eiffel Tower");

      ArgumentCaptor<McpSchema.CallToolRequest> requestCaptor =
          ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
      verify(mcpClient, times(1)).callTool(requestCaptor.capture());
      McpSchema.CallToolRequest request = requestCaptor.getValue();
      assertThat(request.name()).isEqualTo("trivago-accommodation-radius-search");
      assertThat(request.arguments()).doesNotContainKey("radius");
      assertThat(result).hasSize(1);
      assertThat(result.get(0).get("accommodation_id")).isEqualTo("B");
    }

    @Test
    void invalidOutputReturnsEmptyList() {
      stubParams(
          "{\"query\":\"Paris\",\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\",\"adults\":2,\"rooms\":1}");
      McpSchema.CallToolResult toolResult = mock(McpSchema.CallToolResult.class);
      when(toolResult.structuredContent())
          .thenReturn(Map.of("output", "not valid json", "system_message", "ok"));
      when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(toolResult);

      List<Map<String, Object>> result =
          travelAgent.searchAccommodationsDirect("Find a hotel in Paris");

      assertThat(result).isEmpty();
    }

    @Test
    void nullAccommodationEntryReturnsEmptyList() {
      stubParams(
          "{\"query\":\"Paris\",\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\",\"adults\":2,\"rooms\":1}");
      McpSchema.CallToolResult toolResult = mock(McpSchema.CallToolResult.class);
      when(toolResult.structuredContent())
          .thenReturn(Map.of("output", "[null]", "system_message", "ok"));
      when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(toolResult);

      List<Map<String, Object>> result =
          travelAgent.searchAccommodationsDirect("Find a hotel in Paris");

      assertThat(result).isEmpty();
    }

    @Test
    void missingOutputReturnsEmptyList() {
      stubParams(
          "{\"query\":\"Paris\",\"arrival\":\"2099-04-10\",\"departure\":\"2099-04-12\",\"adults\":2,\"rooms\":1}");
      McpSchema.CallToolResult toolResult = mock(McpSchema.CallToolResult.class);
      when(toolResult.structuredContent()).thenReturn(Map.of("system_message", "ok"));
      when(mcpClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(toolResult);

      List<Map<String, Object>> result =
          travelAgent.searchAccommodationsDirect("Find a hotel in Paris");

      assertThat(result).isEmpty();
    }

    private void stubParams(String json) {
      when(chatClient.prompt()).thenReturn(requestSpec);
      when(requestSpec.system(anyString())).thenReturn(requestSpec);
      when(requestSpec.user(anyString())).thenReturn(requestSpec);
      when(requestSpec.call()).thenReturn(callResponse);
      when(callResponse.content()).thenReturn(json);
    }
  }

  @Nested
  class ExtractPreferences {
    @Test
    void extractsAndMergesPreferences() {
      User user = new User();
      user.setPreferences("{\"style\":\"beach\"}");

      when(chatClient.prompt()).thenReturn(requestSpec);
      when(requestSpec.system(anyString())).thenReturn(requestSpec);
      when(requestSpec.user(anyString())).thenReturn(requestSpec);
      when(requestSpec.call()).thenReturn(callResponse);
      when(callResponse.content()).thenReturn("{\"budget\":200}");

      travelAgent.extractPreferences(user, "I want a hotel under €200");

      assertThat(user.getPreferences()).contains("\"budget\":200");
      assertThat(user.getPreferences()).contains("\"style\":\"beach\"");
    }

    @Test
    void silentlyFailsOnBadResponse() {
      User user = new User();
      user.setPreferences("{\"style\":\"beach\"}");

      when(chatClient.prompt()).thenReturn(requestSpec);
      when(requestSpec.system(anyString())).thenReturn(requestSpec);
      when(requestSpec.user(anyString())).thenReturn(requestSpec);
      when(requestSpec.call()).thenReturn(callResponse);
      when(callResponse.content()).thenReturn("invalid json");

      travelAgent.extractPreferences(user, "hello I want to search for a hotel room");

      assertThat(user.getPreferences()).isEqualTo("{\"style\":\"beach\"}");
    }

    @Test
    void skipsNullValues() {
      User user = new User();
      user.setPreferences("{\"style\":\"beach\"}");

      when(chatClient.prompt()).thenReturn(requestSpec);
      when(requestSpec.system(anyString())).thenReturn(requestSpec);
      when(requestSpec.user(anyString())).thenReturn(requestSpec);
      when(requestSpec.call()).thenReturn(callResponse);
      when(callResponse.content()).thenReturn("{\"budget\":200,\"style\":null}");

      travelAgent.extractPreferences(user, "Find me a hotel under $200");

      assertThat(user.getPreferences()).contains("\"budget\":200"); // new value added
      assertThat(user.getPreferences()).contains("\"style\":\"beach\""); // unchanged, null skipped
    }

    @Test
    void handlesMarkdownWrappedJson() {
      User user = new User();
      user.setPreferences("{}");

      when(chatClient.prompt()).thenReturn(requestSpec);
      when(requestSpec.system(anyString())).thenReturn(requestSpec);
      when(requestSpec.user(anyString())).thenReturn(requestSpec);
      when(requestSpec.call()).thenReturn(callResponse);
      when(callResponse.content()).thenReturn("```json\n{\"budget\":100}\n```");

      travelAgent.extractPreferences(user, "my budget is $100");

      assertThat(user.getPreferences()).contains("\"budget\":100");
    }
  }
}
