package org.snippetsearcher.permissions.infrastructure.auth0;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SearchQueryTest {

  @Test
  void searchesByPrefixAndLeavesTheCallerOut() {
    assertThat(SearchQuery.of("ana", "auth0|caller", List.of()))
        .isEqualTo("name:ana* AND NOT user_id:\"auth0|caller\"");
  }

  @Test
  void anEmptyNameOnlyLeavesTheCallerOut() {
    assertThat(SearchQuery.of("", "auth0|caller", List.of()))
        .isEqualTo("NOT user_id:\"auth0|caller\"");
  }

  @Test
  void keepsOnlyTheUsersOfTheEnvironmentsConnection() {
    assertThat(SearchQuery.of("ana", "auth0|caller", List.of("snippet-searcher-prod")))
        .isEqualTo(
            "name:ana* AND NOT user_id:\"auth0|caller\""
                + " AND (identities.connection:\"snippet-searcher-prod\")");
  }

  @Test
  void acceptsAUserOfAnyOfSeveralConnections() {
    assertThat(
            SearchQuery.of("", "x", List.of("Username-Password-Authentication", "google-oauth2")))
        .isEqualTo(
            "NOT user_id:\"x\" AND (identities.connection:\"Username-Password-Authentication\""
                + " OR identities.connection:\"google-oauth2\")");
  }

  @Test
  void quotesTheConnectionsSafely() {
    assertThat(SearchQuery.of("", "x", List.of("odd\"name")))
        .endsWith("(identities.connection:\"odd\\\"name\")");
  }

  @Test
  void escapesLuceneSpecialCharacters() {
    assertThat(SearchQuery.escaped("a:b*c?(d)\"e\\f/g+h-i!j^k~l[m]{n}&|="))
        .isEqualTo("a\\:b\\*c\\?\\(d\\)\\\"e\\\\f\\/g\\+h\\-i\\!j\\^k\\~l\\[m\\]\\{n\\}\\&\\|\\=");
  }

  @Test
  void keepsSpacesInsideThePrefix() {
    assertThat(SearchQuery.of("ana\tp", "x", List.of())).startsWith("name:ana\\ p* AND");
  }

  @Test
  void dropsWhatCannotBeEscaped() {
    assertThat(SearchQuery.escaped("<ana>")).isEqualTo("ana");
  }

  @Test
  void quotesTheCallerSafely() {
    assertThat(SearchQuery.of("", "odd\"id\\", List.of()))
        .isEqualTo("NOT user_id:\"odd\\\"id\\\\\"");
  }

  @Test
  void keepsAccentsAndOtherLetters() {
    assertThat(SearchQuery.escaped("Pérez Ñ")).isEqualTo("Pérez\\ Ñ");
  }

  @Test
  void looksUpExactlyTheseIdsQuoted() {
    assertThat(SearchQuery.ofIds(List.of("auth0|ana", "odd\"id")))
        .isEqualTo("user_id:\"auth0|ana\" OR user_id:\"odd\\\"id\"");
  }
}
