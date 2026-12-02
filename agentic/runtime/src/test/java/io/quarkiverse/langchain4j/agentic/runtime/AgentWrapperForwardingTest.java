package io.quarkiverse.langchain4j.agentic.runtime;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import dev.langchain4j.agentic.internal.InternalAgent;

/**
 * LangChain4j reads an agent of the extension through {@link AbstractQuarkusAgent} or
 * {@link AbstractQuarkusDecisionAgent}, which wrap the LangChain4j agent. A method of {@link InternalAgent} that they
 * leave at its default hides what the wrapped agent answers, as it happened for {@code activationCondition()}. This
 * class only exists to catch the methods that a new LangChain4j version adds to {@link InternalAgent}.
 */
class AgentWrapperForwardingTest {

    /**
     * The methods that are right as inherited: {@code leaf()} is derived from {@code subagents()}, which is forwarded.
     */
    private static final Set<String> NOT_FORWARDED = Set.of("leaf");

    @Test
    void abstractQuarkusAgentForwardsTheMethodsOfInternalAgent() {
        assertForwardsTheMethodsOfInternalAgent(AbstractQuarkusAgent.class);
    }

    @Test
    void abstractQuarkusDecisionAgentForwardsTheMethodsOfInternalAgent() {
        assertForwardsTheMethodsOfInternalAgent(AbstractQuarkusDecisionAgent.class);
    }

    private static void assertForwardsTheMethodsOfInternalAgent(Class<?> wrapper) {
        List<String> notForwarded = new ArrayList<>();
        // the public methods of the interface and of the ones it extends
        for (Method method : InternalAgent.class.getMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || NOT_FORWARDED.contains(method.getName())) {
                continue;
            }
            try {
                wrapper.getDeclaredMethod(method.getName(), method.getParameterTypes());
            } catch (NoSuchMethodException e) {
                notForwarded.add(method.toString());
            }
        }
        Assertions.assertEquals(List.of(), notForwarded,
                "'" + wrapper.getName() + "' does not declare these methods of '" + InternalAgent.class.getName()
                        + "': forward each of them to the wrapped agent, or add it to NOT_FORWARDED with the reason "
                        + "why it is right as inherited");
    }
}
