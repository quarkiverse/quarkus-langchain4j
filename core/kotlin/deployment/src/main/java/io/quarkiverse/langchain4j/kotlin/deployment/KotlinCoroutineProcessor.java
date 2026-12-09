package io.quarkiverse.langchain4j.kotlin.deployment;

import io.quarkiverse.langchain4j.kotlin.runtime.KotlinCoroutineSupportImpl;
import io.quarkiverse.langchain4j.spi.KotlinCoroutineSupportHolder;
import io.quarkus.core.Phase;
import io.quarkus.core.deployment.service.ServiceRegistrar;
import io.quarkus.deployment.annotations.BuildStep;

public class KotlinCoroutineProcessor {

    @BuildStep
    void registerKotlinCoroutineSupport(ServiceRegistrar serviceRegistrar) {
        serviceRegistrar
                .forService("io.quarkiverse.langchain4j.kotlin.coroutine-support")
                .atPhase(Phase.STATIC_INIT)
                .onStart(ctx -> KotlinCoroutineSupportHolder.register(new KotlinCoroutineSupportImpl()));
    }
}
