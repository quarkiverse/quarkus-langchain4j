package io.quarkiverse.langchain4j.samples;

import java.util.function.Supplier;

import jakarta.enterprise.inject.spi.CDI;

import dev.langchain4j.model.chat.ChatModel;

public class RetryingChatModelSupplier implements Supplier<ChatModel> {

    @Override
    public ChatModel get() {
        return CDI.current().select(RetryingChatModel.class).get(); // <1>
    }
}
