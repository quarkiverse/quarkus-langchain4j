package io.quarkiverse.langchain4j.chatscopes.email.deployment;

import java.util.List;

import io.quarkiverse.langchain4j.chatscopes.deployment.ChatRouteBuildItem;
import io.quarkiverse.langchain4j.chatscopes.email.internal.EmailChatRouteHandler;
import io.quarkiverse.langchain4j.chatscopes.email.internal.MailboxPoller;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.FeatureBuildItem;

public class ChatScopeEmailProcessor {

    private static final String FEATURE = "chat-routes-email";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    /**
     * The mailbox is only polled when the application has chat routes to answer the emails with.
     */
    @BuildStep
    void registerBeans(List<ChatRouteBuildItem> routes, BuildProducer<AdditionalBeanBuildItem> producer) {
        if (routes.isEmpty()) {
            return;
        }
        producer.produce(AdditionalBeanBuildItem.builder()
                .addBeanClasses(MailboxPoller.class, EmailChatRouteHandler.class)
                .setUnremovable()
                .build());
    }
}
