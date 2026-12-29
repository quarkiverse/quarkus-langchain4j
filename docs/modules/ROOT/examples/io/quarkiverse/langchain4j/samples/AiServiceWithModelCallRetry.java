package io.quarkiverse.langchain4j.samples;

import io.quarkiverse.langchain4j.RegisterAiService;

@RegisterAiService(chatLanguageModelSupplier = RetryingChatModelSupplier.class, tools = EmailService.class)
public interface AiServiceWithModelCallRetry {

    String chat(String message); // <1>
}
