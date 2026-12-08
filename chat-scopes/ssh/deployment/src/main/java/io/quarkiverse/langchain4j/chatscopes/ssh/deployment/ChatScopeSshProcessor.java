package io.quarkiverse.langchain4j.chatscopes.ssh.deployment;

import java.util.List;

import io.quarkiverse.langchain4j.chatscopes.deployment.ChatRouteBuildItem;
import io.quarkiverse.langchain4j.chatscopes.ssh.internal.SshChatRouteHandler;
import io.quarkiverse.langchain4j.chatscopes.ssh.internal.SshChatRouteServer;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.SystemPropertyBuildItem;

public class ChatScopeSshProcessor {

    private static final String FEATURE = "chat-routes-ssh";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    /**
     * Apache SSHD adds the BouncyCastle provider it verifies Ed25519 keys with to the JVM wide list of security
     * providers. After a live reload in dev mode, the new class loader would then get the provider of the previous
     * one and fail with a {@link ClassCastException}. Keeping the provider private to SSHD avoids that.
     */
    @BuildStep
    SystemPropertyBuildItem privateBouncyCastleProvider() {
        return new SystemPropertyBuildItem("org.apache.sshd.security.provider.BC.useNamed", "false");
    }

    /**
     * The SSH server is only started when the application has chat routes to serve.
     */
    @BuildStep
    void registerBeans(List<ChatRouteBuildItem> routes, BuildProducer<AdditionalBeanBuildItem> producer) {
        if (routes.isEmpty()) {
            return;
        }
        producer.produce(AdditionalBeanBuildItem.builder()
                .addBeanClasses(SshChatRouteServer.class, SshChatRouteHandler.class)
                .setUnremovable()
                .build());
    }
}
