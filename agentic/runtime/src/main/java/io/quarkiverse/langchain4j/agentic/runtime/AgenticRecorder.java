package io.quarkiverse.langchain4j.agentic.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.util.TypeLiteral;

import org.jboss.logging.Logger;

import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.agentic.AgenticServices.AgentConfigurator;
import dev.langchain4j.agentic.agent.DecisionAgentBuilder;
import dev.langchain4j.agentic.declarative.DeclarativeUtil;
import dev.langchain4j.agentic.declarative.SupplierParameterResolver;
import dev.langchain4j.agentic.internal.InternalAgent;
import dev.langchain4j.agentic.observability.AgentListener;
import dev.langchain4j.agentic.observability.AgentMonitor;
import dev.langchain4j.agentic.observability.ComposedAgentListener;
import dev.langchain4j.agentic.scope.AgenticScopeSerializer;
import dev.langchain4j.agentic.scope.AgenticScopeStore;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.decision.DecisionModel;
import dev.langchain4j.service.decision.ThresholdProvider;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.spi.ExecutorProvider;
import io.quarkiverse.langchain4j.agentic.runtime.devui.DevAgentMonitorHolder;
import io.quarkiverse.langchain4j.runtime.decision.ConfiguredThresholds;
import io.quarkiverse.langchain4j.runtime.skills.SkillsConfigurator;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ClientProxy;
import io.quarkus.arc.SyntheticCreationalContext;
import io.quarkus.arc.runtime.BeanContainer;
import io.quarkus.runtime.RuntimeValue;
import io.quarkus.runtime.annotations.Recorder;
import io.quarkus.runtime.annotations.RuntimeInit;
import io.quarkus.runtime.annotations.StaticInit;
import io.quarkus.runtime.configuration.ConfigurationException;
import io.smallrye.common.annotation.Identifier;

@Recorder
public class AgenticRecorder {

    private static final Logger log = Logger.getLogger(AgenticRecorder.class);
    private static volatile Set<String> agentsWithMcpToolBox = Collections.emptySet();
    private static volatile Set<String> agentsWithScopeStoreSupplier = Collections.emptySet();
    private static volatile Map<String, List<String>> agentsWithToolBox = Map.of();
    private static volatile Map<String, List<String>> agentsWithSkills = Map.of();
    private static volatile Set<String> leafAgentClassNames = Collections.emptySet();
    private static volatile Set<String> devModeRootAgentClassNames = Collections.emptySet();
    private static volatile Map<String, AgentClassCreateInfo> agentClassMetadata = Map.of();
    private static volatile Map<String, DecisionAgentInfo> decisionAgents = Map.of();
    private static volatile Map<String, AiAgentCreateInfo> classBasedAgents = Map.of();
    private static volatile Set<String> instanceAgentBeanClassNames = Collections.emptySet();
    private static volatile Set<String> listenerBeansHelperAgentClassNames = Collections.emptySet();
    private static volatile AgenticRuntimeConfig classBasedAgentsRuntimeConfig;

    private static final Function<InternalAgent, Object> AGENT_INSTANCE_FACTORY = internalAgent -> {
        AgentClassCreateInfo info = agentClassMetadata.get(internalAgent.type().getName());
        if (info == null) {
            throw new RuntimeException("No generated agent class for: " + internalAgent.type().getName());
        }
        try {
            return Class.forName(info.implClassName(), true,
                    Thread.currentThread().getContextClassLoader())
                    .getConstructor(InternalAgent.class)
                    .newInstance(internalAgent);
        } catch (Exception e) {
            throw new RuntimeException("Unable to create agent class '" + info.implClassName() + "'", e);
        }
    };

    /**
     * The helper objects of an agent type: the bean of a class-based agent, whose instance helper methods are invoked
     * through its client proxy, and the helper giving the {@code AgentListener} beans to the agents that the
     * configurator does not reach, see {@link AgentListenerBeansHelper}. A bean with an instance agent method is not
     * returned: langchain4j-agentic has it already as the first helper object of the subagent, the instance that the
     * sub-agent resolver returns, and returning it again would be a second helper object for a {@code @Dependent} bean.
     */
    private static final Function<Class<?>, List<?>> HELPER_OBJECTS_RESOLVER = new Function<>() {
        @Override
        public List<?> apply(Class<?> agentType) {
            String name = agentType.getName();
            List<Object> helperObjects = new ArrayList<>(2);
            if (classBasedAgents.containsKey(name)) {
                helperObjects.add(Arc.container().instance(agentType).get());
            }
            if (listenerBeansHelperAgentClassNames.contains(name)) {
                helperObjects.add(AgentListenerBeansHelper.INSTANCE);
            }
            return helperObjects;
        }
    };

    /**
     * The configurator of an agent of the extension: the given consumer tweaks each agent of the system, and the
     * other hooks bring the beans, the generated agent classes and the memory id of a scoped instance.
     */
    private static AgentConfigurator agentConfigurator(QuarkusAgenticContextConsumer contextConsumer,
            Supplier<Object> defaultMemoryIdSupplier, SyntheticCreationalContext<?> cdiContext) {
        var builder = AgentConfigurator.builder()
                .configurator(contextConsumer)
                .agentInstanceFactory(AGENT_INSTANCE_FACTORY)
                .defaultMemoryIdSupplier(defaultMemoryIdSupplier)
                .helperObjectsResolver(HELPER_OBJECTS_RESOLVER);
        if (!leafAgentClassNames.contains(contextConsumer.aiAgentCreateInfo().agentClassName())) {
            // Class-based workflow roots are cached for the application lifetime in AgentClassSupport.
            var subAgents = (cdiContext != null)
                    ? cdiContext.getInjectedReference(INTERNAL_AGENT_INSTANCE, Any.Literal.INSTANCE)
                    : Arc.container().select(InternalAgent.class, Any.Literal.INSTANCE);
            builder.subAgentResolver(new QuarkusSubAgentResolver(subAgents));
        }
        return builder.build();
    }

    private final RuntimeValue<AgenticRuntimeConfig> runtimeConfig;

    public AgenticRecorder(RuntimeValue<AgenticRuntimeConfig> runtimeConfig) {
        this.runtimeConfig = runtimeConfig;
    }

    @StaticInit
    public void setAgentsWithMcpToolBox(Set<String> agentsWithMcpToolBox) {
        AgenticRecorder.agentsWithMcpToolBox = Collections.unmodifiableSet(agentsWithMcpToolBox);
    }

    /**
     * @param classNames the names of the agent types that supply their own {@code AgenticScopeStore}, which takes
     *        precedence over the bean
     */
    @StaticInit
    public void setAgentsWithScopeStoreSupplier(Set<String> classNames) {
        AgenticRecorder.agentsWithScopeStoreSupplier = Collections.unmodifiableSet(classNames);
    }

    @StaticInit
    public void setAgentsWithToolBox(Map<String, List<String>> agentsWithToolBox) {
        AgenticRecorder.agentsWithToolBox = Map.copyOf(agentsWithToolBox);
    }

    @StaticInit
    public void setAgentsWithSkills(Map<String, List<String>> agentsWithSkills) {
        AgenticRecorder.agentsWithSkills = Map.copyOf(agentsWithSkills);
    }

    @StaticInit
    public void setLeafAgentClassNames(Set<String> leafAgentClassNames) {
        AgenticRecorder.leafAgentClassNames = Collections.unmodifiableSet(leafAgentClassNames);
    }

    /**
     * @param classNames the names of the agent types that get the {@code AgentListener} beans from
     *        {@link AgentListenerBeansHelper}
     */
    @StaticInit
    public void setListenerBeansHelperAgentClassNames(Set<String> classNames) {
        AgenticRecorder.listenerBeansHelperAgentClassNames = Collections.unmodifiableSet(classNames);
    }

    @StaticInit
    public void setAgentClassMetadata(Map<String, AgentClassCreateInfo> metadata) {
        AgenticRecorder.agentClassMetadata = Map.copyOf(metadata);
    }

    /**
     * @param decisionAgents the decision agents, keyed by the name of their interface
     */
    @StaticInit
    public void setDecisionAgents(Map<String, DecisionAgentInfo> decisionAgents) {
        AgenticRecorder.decisionAgents = Map.copyOf(decisionAgents);
    }

    /**
     * Fails the startup when a threshold of a decision agent is configured with an invalid value or for an agent on
     * which it would have no effect, and warns about the keys that match no decision agent.
     */
    @RuntimeInit
    public void validateDecisionAgentConfig() {
        Map<String, List<DecisionAgentInfo>> agentsByName = new HashMap<>();
        for (DecisionAgentInfo agent : decisionAgents.values()) {
            List<DecisionAgentInfo> agents = agentsByName.get(agent.agentName());
            if (agents == null) {
                agents = new ArrayList<>();
                agentsByName.put(agent.agentName(), agents);
            }
            agents.add(agent);
        }
        for (Map.Entry<String, AgenticRuntimeConfig.DecisionAgentConfig> entry : runtimeConfig.getValue().decisionAgents()
                .entrySet()) {
            String agentName = entry.getKey();
            AgenticRuntimeConfig.DecisionAgentConfig config = entry.getValue();
            String key = "quarkus.langchain4j.agentic.decision-agent.\"" + agentName + "\"";
            ConfiguredThresholds.validate(key, config.threshold(), config.thresholdByModel());
            List<DecisionAgentInfo> agents = agentsByName.get(agentName);
            if (agents == null) {
                log.warnf("The configuration '%s' has no effect: there is no decision agent named '%s'", key, agentName);
                continue;
            }
            for (DecisionAgentInfo agent : agents) {
                if (!agent.booleanAnswer()) {
                    throw new ConfigurationException(("The configuration '%s' has no effect: the decision agent '%s' has "
                            + "no boolean answer, so a threshold would never be used. Apply it to the probabilities of its "
                            + "YesNoAnswer, Choice or Scale answer instead").formatted(key, agentName));
                }
                if (agent.hasThresholdSupplier()) {
                    throw new ConfigurationException(("The configuration '%s' has no effect: the decision agent '%s' "
                            + "declares a @DecisionThresholdSupplier method, which takes precedence").formatted(key,
                                    agentName));
                }
            }
        }
    }

    @RuntimeInit
    public void registerAgenticScopeDeserializationTypes(Set<String> classNames) {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        AgenticScopeSerializer.withClassLoader(cl);
        for (String className : classNames) {
            try {
                AgenticScopeSerializer.allowDeserializationType(Class.forName(className, true, cl));
            } catch (ClassNotFoundException e) {
                log.warnf("Unable to register class '%s' for AgenticScope deserialization", className);
            }
        }
    }

    @RuntimeInit
    public void registerSupplierParameterResolver(Set<String> qualifierNames) {
        // langchain4j-agentic is not reloaded in dev mode: replace the resolver registered before the restart
        List<SupplierParameterResolver> resolvers = DeclarativeUtil.getSupplierParameterResolvers();
        for (SupplierParameterResolver resolver : resolvers) {
            if (resolver instanceof CdiSupplierParameterResolver) {
                resolvers.remove(resolver);
            }
        }
        DeclarativeUtil.addSupplierParameterResolver(
                new CdiSupplierParameterResolver(Collections.unmodifiableSet(qualifierNames)));
    }

    /**
     * Initializes the class-based agents, the beans whose agentic method is {@code native}, and the beans with an
     * instance agent method; called at every start, so that the agents created before a restart in dev mode are
     * forgotten.
     *
     * @param agents the class-based agents, keyed by class name
     * @param instanceAgentBeanClassNames the names of the beans with an instance {@code @Agent} or
     *        {@code @HumanInTheLoop} method
     * @param perInstanceScopeClassNames the names of the class-based agents whose scope is neither the application
     *        scope nor {@code @Singleton}
     */
    @RuntimeInit
    public void initClassBasedAgents(Map<String, AiAgentCreateInfo> agents, Set<String> instanceAgentBeanClassNames,
            Set<String> perInstanceScopeClassNames) {
        AgenticRecorder.classBasedAgents = Map.copyOf(agents);
        AgenticRecorder.instanceAgentBeanClassNames = Set.copyOf(instanceAgentBeanClassNames);
        AgenticRecorder.classBasedAgentsRuntimeConfig = runtimeConfig.getValue();
        AgentClassSupport.init(AgenticRecorder::createClassBasedAgent, agents.keySet(), perInstanceScopeClassNames);
    }

    /**
     * Makes langchain4j-agentic run the parallel and asynchronous agents on the executor of the core extension, which
     * propagates the request context.
     */
    @RuntimeInit
    public void registerExecutorProvider() {
        ExecutorProvider.set(new QuarkusExecutorProvider());
    }

    @RuntimeInit
    public void setDevUIAllowedAgentClassNames(Set<String> classNames) {
        DevAgentMonitorHolder.allowedAgentClassNames = Collections.unmodifiableSet(classNames);
    }

    @RuntimeInit
    public void enableDevModeMonitoring(Set<String> rootAgentClassNames) {
        DevAgentMonitorHolder.reset();
        AgenticRecorder.devModeRootAgentClassNames = Collections.unmodifiableSet(rootAgentClassNames);
        for (String className : rootAgentClassNames) {
            try {
                Class<?> clazz = Class.forName(className, true, Thread.currentThread().getContextClassLoader());
                if (classBasedAgents.containsKey(className)) {
                    AgentClassSupport.rootAgent(clazz);
                } else {
                    ClientProxy.unwrap(Arc.container().select(clazz).get());
                }
            } catch (Exception e) {
                log.warn("Failed to eagerly initialize root agent for dev mode topology: " + className, e);
            }
        }
    }

    @RuntimeInit
    public void validateSkillNames(BeanContainer beanContainer, Set<String> skillNames) {
        SkillsConfigurator configurator = beanContainer.beanInstance(SkillsConfigurator.class);
        if (configurator == null) {
            throw new IllegalStateException(
                    "@Skills annotation requires the quarkus-langchain4j-skills extension");
        }
        configurator.createToolProvider(new ArrayList<>(skillNames));
    }

    @RuntimeInit
    public Function<SyntheticCreationalContext<Object>, Object> createAiAgent(AiAgentCreateInfo info) {
        return new Function<>() {
            @Override
            public Object apply(SyntheticCreationalContext<Object> cdiContext) {
                Class<?> agentClass = loadClassSafe(info);
                // an instance of an agent with a scope other than the application scope has its own memory id
                String instanceMemoryId = info.perInstanceScope() ? UUID.randomUUID().toString() : null;
                Supplier<Object> defaultMemoryIdSupplier = instanceMemoryId == null ? null : () -> instanceMemoryId;
                QuarkusAgenticContextConsumer contextConsumer = new QuarkusAgenticContextConsumer(
                        cdiContext.getInjectedReference(TOOL_PROVIDER_INSTANCE),
                        cdiContext.getInjectedReference(AGENT_LISTENER_INSTANCE),
                        cdiContext.getInjectedReference(AGENTIC_SCOPE_STORE_INSTANCE), info, null,
                        runtimeConfig.getValue());
                Object agent;
                if (info.isDecisionAgent()) {
                    agent = createDecisionAgent(agentClass, info, info.decisionModelInfo().resolve(cdiContext),
                            cdiContext.getInjectedReference(TOOL_PROVIDER_INSTANCE),
                            cdiContext.getInjectedReference(AGENT_LISTENER_INSTANCE),
                            cdiContext.getInjectedReference(AGENTIC_SCOPE_STORE_INSTANCE), defaultMemoryIdSupplier);
                } else {
                    ChatModel chatModel = info.chatModelInfo().resolve(cdiContext);
                    agent = AgenticServices.createAgenticSystem(agentClass, chatModel,
                            agentConfigurator(contextConsumer, defaultMemoryIdSupplier, cdiContext));
                }
                if (instanceMemoryId != null && agent instanceof AbstractQuarkusAgent quarkusAgent) {
                    quarkusAgent.setInstanceMemoryId(instanceMemoryId);
                }

                if (devModeRootAgentClassNames.contains(info.agentClassName())
                        && agent instanceof InternalAgent rootAgent) {
                    registerDevModeMonitor(info.agentClassName(), rootAgent);
                }

                if (info.hasInterceptorBindings()) {
                    Object originalAgent = agent;
                    agent = cdiContext.getInterceptionProxy().create(originalAgent);
                    try {
                        originalAgent.getClass().getMethod("setAgentProxy", Object.class)
                                .invoke(originalAgent, agent);
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to set agent proxy on " + originalAgent.getClass(), e);
                    }
                }
                return agent;
            }
        };
    }

    /**
     * Builds a decision agent directly, rather than with {@link AgenticServices#createAgenticSystem}, which only
     * recognizes the decision agents whose {@code @Agent} method is annotated with {@code @Decide} or that declare a
     * {@code @DecisionModelSupplier} method, and not those returning an object with {@code @Decide} fields.
     */
    private static Object createDecisionAgent(Class<?> agentClass, AiAgentCreateInfo info, DecisionModel decisionModel,
            Instance<ToolProvider> toolProviders, Instance<AgentListener> listeners,
            Instance<AgenticScopeStore> agenticScopeStores, Supplier<Object> defaultMemoryIdSupplier) {
        DecisionAgentBuilder<?> builder = DecisionAgentBuilder.withoutDeclarativeConfiguration(agentClass);
        DeclarativeUtil.configureDecisionAgent(agentClass, builder,
                agentConfigurator(
                        new QuarkusAgenticContextConsumer(toolProviders, listeners, agenticScopeStores, info,
                                decisionModel,
                                classBasedAgentsRuntimeConfig),
                        defaultMemoryIdSupplier, null));
        return builder.build();
    }

    /**
     * Creates the LangChain4j agent object of a class-based agent, an instance of its generated subclass, on its
     * first use: the bean of the class is its helper object, and its sub-agents are resolved like the ones of an
     * agent interface. The chat model and the decision model are looked up in the container.
     */
    private static Object createClassBasedAgent(Class<?> agentClass) {
        AiAgentCreateInfo info = classBasedAgents.get(agentClass.getName());
        if (info == null) {
            throw new IllegalStateException("The class " + agentClass.getName() + " is not a class-based agent");
        }
        Instance<ToolProvider> toolProviders = Arc.container().select(ToolProvider.class);
        Instance<AgentListener> listeners = Arc.container().select(AgentListener.class);
        Instance<AgenticScopeStore> agenticScopeStores = Arc.container().select(AgenticScopeStore.class);
        Supplier<Object> defaultMemoryIdSupplier = info.perInstanceScope() ? AgentClassSupport::currentInstanceMemoryId
                : null;
        Object agent;
        if (info.isDecisionAgent()) {
            agent = createDecisionAgent(agentClass, info, info.decisionModelInfo().resolve(), toolProviders, listeners,
                    agenticScopeStores, defaultMemoryIdSupplier);
        } else {
            ChatModel chatModel = info.chatModelInfo().resolve();
            agent = AgenticServices.createAgenticSystem(agentClass, chatModel,
                    agentConfigurator(
                            new QuarkusAgenticContextConsumer(toolProviders, listeners, agenticScopeStores, info,
                                    null, classBasedAgentsRuntimeConfig),
                            defaultMemoryIdSupplier, null));
        }
        if (devModeRootAgentClassNames.contains(agentClass.getName()) && agent instanceof InternalAgent rootAgent) {
            registerDevModeMonitor(agentClass.getName(), rootAgent);
        }
        return agent;
    }

    /**
     * Attaches an {@link AgentMonitor} at the root of a dev mode agentic system, where it is inherited by every
     * sub-agent, reusing the monitor of a {@code MonitoredAgent} root instead of adding a second one. The instances of
     * a root agent class, as the beans of a scope other than the application scope, share one monitor and one entry of
     * the Dev UI; a {@code MonitoredAgent} instance replaces the previous one.
     */
    private static void registerDevModeMonitor(String agentClassName, InternalAgent rootAgent) {
        AgentMonitor ownMonitor = ComposedAgentListener.listenerOfType(rootAgent.listener(), AgentMonitor.class);
        if (ownMonitor != null) {
            DevAgentMonitorHolder.register(agentClassName, rootAgent, ownMonitor);
        } else {
            rootAgent.registerInheritedParentListener(DevAgentMonitorHolder.sharedMonitor(agentClassName, rootAgent));
        }
    }

    private record QuarkusSubAgentResolver(Instance<InternalAgent> subAgents) implements Function<Class<?>, Object> {

        @Override
        public Object apply(Class<?> subAgentClass) {
            if (subAgentClass == null) {
                return null;
            }

            // A leaf keeps its parent and inherited listeners. Give each workflow its own agent object.
            // The class-based agent still routes calls through the CDI bean for interception.
            if (classBasedAgents.containsKey(subAgentClass.getName())) {
                return leafAgentClassNames.contains(subAgentClass.getName()) ? createClassBasedAgent(subAgentClass)
                        : null;
            }

            // a bean with an instance agent method is invoked through its client proxy, so that its interceptors
            // apply, and is its own helper object
            if (instanceAgentBeanClassNames.contains(subAgentClass.getName())) {
                return Arc.container().select(subAgentClass).get();
            }

            if (!leafAgentClassNames.contains(subAgentClass.getName())) {
                return null;
            }

            try {
                var subAgent = subAgents.select(Identifier.Literal.of(subAgentClass.getName()));
                if (subAgent.isResolvable()) {
                    return subAgent.get();
                }
                return unwrapProxies(Arc.container().select(subAgentClass).orNull());
            } catch (Exception e) {
                log.debugf(e,
                        "Unable to resolve CDI sub-agent '%s'; falling back to LangChain4j internal creation",
                        subAgentClass.getName());
                return null;
            }
        }

        private static Object unwrapProxies(Object resolved) {
            if (resolved instanceof ClientProxy) {
                resolved = ClientProxy.unwrap(resolved);
            }
            return resolved;
        }
    }

    private static Class<?> loadClassSafe(AiAgentCreateInfo info) {
        try {
            return Class.forName(info.agentClassName(), true, Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException e) {
            log.error("Unable to load agent class '" + info.agentClassName() + "'", e);
            throw new RuntimeException(e);
        }
    }

    private static final TypeLiteral<Instance<InternalAgent>> INTERNAL_AGENT_INSTANCE = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ToolProvider>> TOOL_PROVIDER_INSTANCE = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<AgentListener>> AGENT_LISTENER_INSTANCE = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<AgenticScopeStore>> AGENTIC_SCOPE_STORE_INSTANCE = new TypeLiteral<>() {
    };

    /**
     * @param toolProviders the {@code ToolProvider} beans, for the agents with an MCP tool box
     * @param listeners the {@code AgentListener} beans, registered on every agent
     * @param agenticScopeStores the {@code AgenticScopeStore} bean, if any, set on every agent orchestrating subagents
     *        that does not supply its own; langchain4j-agentic uses the one of the root agent
     * @param decisionModel the decision model of the decision agent whose bean is being created, {@code null} when
     *        it is provided by its {@code @DecisionModelSupplier} method or when the bean is not a decision agent
     */
    private record QuarkusAgenticContextConsumer(Instance<ToolProvider> toolProviders, Instance<AgentListener> listeners,
            Instance<AgenticScopeStore> agenticScopeStores, AiAgentCreateInfo aiAgentCreateInfo, DecisionModel decisionModel,
            AgenticRuntimeConfig runtimeConfig)
            implements
                Consumer<AgenticServices.DeclarativeAgentCreationContext<?>> {

        @Override
        public void accept(AgenticServices.DeclarativeAgentCreationContext agenticContext) {
            if (agenticContext.agenticService() != null) {
                // an agent orchestrating subagents, like a workflow, a supervisor or a planner agent
                for (AgentListener listener : listeners) {
                    agenticContext.agenticService().listener(listener);
                }
                // more than one store fails the build, unless one is selected with @Alternative and @Priority
                if (!agentsWithScopeStoreSupplier.contains(agenticContext.agentServiceClass().getName())
                        && agenticScopeStores.isResolvable()) {
                    agenticContext.agenticService().agenticScopeStore(agenticScopeStores.get());
                }
                return;
            }
            if (agenticContext.agentBuilder() == null) {
                // a context providing none of the builders known here is left alone
                if (agenticContext.decisionAgentBuilder() != null) {
                    configureDecisionAgent(agenticContext.decisionAgentBuilder(), agenticContext.agentServiceClass());
                }
                return;
            }
            var agentBuilder = agenticContext.agentBuilder();
            String agentClassName = agenticContext.agentServiceClass().getName();

            // MCP ToolProvider support
            if (AgenticRecorder.agentsWithMcpToolBox.contains(agentClassName)) {
                if (toolProviders.isResolvable()) {
                    agentBuilder.toolProvider(toolProviders.get());
                }
            }

            // @ToolBox support — resolve tool beans by class name
            List<String> toolClassNames = AgenticRecorder.agentsWithToolBox.get(agentClassName);
            if (toolClassNames != null) {
                List<Object> tools = new ArrayList<>(toolClassNames.size());
                for (String toolClassName : toolClassNames) {
                    try {
                        Class<?> toolClass = Class.forName(toolClassName, true,
                                Thread.currentThread().getContextClassLoader());
                        tools.add(Arc.container().select(toolClass).get());
                    } catch (ClassNotFoundException e) {
                        throw new RuntimeException("Unable to load @ToolBox class: " + toolClassName, e);
                    }
                }
                agentBuilder.tools(tools.toArray());
            }

            // @Skills support — configure skills tool provider and system message
            List<String> skillNames = AgenticRecorder.agentsWithSkills.get(agentClassName);
            if (skillNames != null) {
                SkillsConfigurator configurator = Arc.container().select(SkillsConfigurator.class).get();
                agentBuilder.toolProvider(configurator.createToolProvider(skillNames));
                String skillsMsg = configurator.buildSkillsSystemMessage(skillNames);
                BiFunction<String, InvocationContext, String> transformer = (
                        msg, ctx) -> (msg != null && !msg.isBlank()) ? msg + "\n\n" + skillsMsg : skillsMsg;
                agentBuilder.systemMessageTransformer(transformer);
            }

            // AgentListener support (unconditional — build-time always adds the injection point)
            for (AgentListener listener : listeners) {
                agentBuilder.listener(listener);
            }
        }

        /**
         * Applies the decision model bean, the configured thresholds and the {@code AgentListener} beans to a decision
         * agent. Its tools, MCP tool boxes and skills are rejected at build time.
         */
        private void configureDecisionAgent(DecisionAgentBuilder<?> builder, Class<?> agentClass) {
            // a @DecisionModelSupplier method has already set the model or its provider, and setting both fails
            if (decisionModel != null && agentClass.getName().equals(aiAgentCreateInfo.agentClassName())
                    && !builder.hasDecisionModel()) {
                builder.decisionModel(decisionModel);
            }

            DecisionAgentInfo info = decisionAgents.get(agentClass.getName());
            AgenticRuntimeConfig.DecisionAgentConfig config = info == null ? null
                    : runtimeConfig.decisionAgents().get(info.agentName());
            if (config != null && info.booleanAnswer() && !info.hasThresholdSupplier()) {
                ThresholdProvider thresholdProvider = ConfiguredThresholds.provider(config.threshold(),
                        config.thresholdByModel());
                if (thresholdProvider != null) {
                    builder.thresholdProvider(thresholdProvider);
                }
            }

            for (AgentListener listener : listeners) {
                builder.listener(listener);
            }
        }
    }
}
