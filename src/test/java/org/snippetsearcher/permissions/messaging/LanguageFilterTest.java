package org.snippetsearcher.permissions.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * A language service ({@code events.language} set, like printscript) only handles the messages of
 * its language. Without it (the default), every message reaches its handlers: see {@link
 * MessageDispatcherTest}.
 */
@SpringBootTest(properties = "events.language=printscript")
@Import(LanguageFilterTest.Handlers.class)
@ActiveProfiles("test")
class LanguageFilterTest {

  @Autowired private MessageDispatcher dispatcher;

  @Test
  void handlesMessagesOfItsLanguage() {
    String snippetId = UUID.randomUUID().toString();

    dispatch(snippetId, "\"language\":\"printscript\"");

    assertThat(Handlers.HANDLED).contains(snippetId);
  }

  @Test
  void ignoresMessagesOfAnotherLanguage() {
    String snippetId = UUID.randomUUID().toString();

    dispatch(snippetId, "\"language\":\"python\"");

    assertThat(Handlers.HANDLED).doesNotContain(snippetId);
  }

  @Test
  void aMessageWithoutLanguageIsUnprocessable() {
    String snippetId = UUID.randomUUID().toString();

    assertThatThrownBy(() -> dispatch(snippetId, "\"other\":\"x\""))
        .isInstanceOf(UnprocessableMessageException.class)
        .hasMessageContaining("language");
  }

  private void dispatch(String snippetId, String extraField) {
    dispatcher.dispatch(
        new EventMessage(
            UUID.randomUUID().toString(),
            Handlers.TYPE,
            null,
            "{\"snippetId\":\"" + snippetId + "\"," + extraField + "}"));
  }

  @TestConfiguration
  static class Handlers {

    static final String TYPE = "test-language";
    static final List<String> HANDLED = new CopyOnWriteArrayList<>();

    @Bean
    MessageHandler<Payload> languageHandler() {
      return MessageHandler.of(TYPE, Payload.class, payload -> HANDLED.add(payload.snippetId()));
    }
  }

  record Payload(@NotBlank String snippetId, @NotBlank String language) {}
}
