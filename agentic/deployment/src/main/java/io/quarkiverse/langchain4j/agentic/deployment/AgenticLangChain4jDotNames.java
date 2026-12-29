package io.quarkiverse.langchain4j.agentic.deployment;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.jandex.DotName;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.agent.ErrorContext;
import dev.langchain4j.agentic.agent.ErrorRecoveryResult;
import dev.langchain4j.agentic.declarative.ActivationCondition;
import dev.langchain4j.agentic.declarative.AgentListenerSupplier;
import dev.langchain4j.agentic.declarative.BeforeCall;
import dev.langchain4j.agentic.declarative.ChatMemoryProviderSupplier;
import dev.langchain4j.agentic.declarative.ChatMemorySupplier;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.agentic.declarative.ConditionalAgent;
import dev.langchain4j.agentic.declarative.ContentRetrieverSupplier;
import dev.langchain4j.agentic.declarative.ErrorHandler;
import dev.langchain4j.agentic.declarative.ExitCondition;
import dev.langchain4j.agentic.declarative.HallucinatedToolNameStrategySupplier;
import dev.langchain4j.agentic.declarative.HumanInTheLoop;
import dev.langchain4j.agentic.declarative.LoopAgent;
import dev.langchain4j.agentic.declarative.Output;
import dev.langchain4j.agentic.declarative.ParallelAgent;
import dev.langchain4j.agentic.declarative.ParallelExecutor;
import dev.langchain4j.agentic.declarative.ParallelMapperAgent;
import dev.langchain4j.agentic.declarative.PlannerAgent;
import dev.langchain4j.agentic.declarative.RetrievalAugmentorSupplier;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.declarative.SupervisorAgent;
import dev.langchain4j.agentic.declarative.ToolProviderSupplier;
import dev.langchain4j.agentic.declarative.ToolSearchStrategySupplier;
import dev.langchain4j.agentic.declarative.ToolsSupplier;
import dev.langchain4j.agentic.observability.AgentListener;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.ResultWithAgenticScope;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.service.MemoryId;
import io.quarkus.arc.processor.DotNames;

public final class AgenticLangChain4jDotNames {

    private static final String AGENTIC_PACKAGE = "dev.langchain4j.agentic.declarative";

    public static final DotName AGENT = DotName.createSimple(Agent.class.getName());
    public static final DotName HUMAN_IN_THE_LOOP_AGENT = DotName.createSimple(HumanInTheLoop.class.getName());
    public static final DotName A2A_AGENT = DotName.createSimple(AGENTIC_PACKAGE + ".A2AClientAgent");
    public static final DotName A2A_SERVER_URL_SUPPLIER = DotName.createSimple(AGENTIC_PACKAGE + ".A2AServerUrlSupplier");
    public static final DotName SUPERVISOR_AGENT = DotName.createSimple(SupervisorAgent.class.getName());
    public static final DotName SEQUENCE_AGENT = DotName.createSimple(SequenceAgent.class.getName());
    public static final DotName PARALLEL_AGENT = DotName.createSimple(ParallelAgent.class.getName());
    public static final DotName PARALLEL_MAPPER_AGENT = DotName.createSimple(ParallelMapperAgent.class.getName());
    public static final DotName LOOP_AGENT = DotName.createSimple(LoopAgent.class.getName());
    public static final DotName CONDITIONAL_AGENT = DotName.createSimple(ConditionalAgent.class.getName());
    public static final DotName PLANNER_AGENT = DotName.createSimple(PlannerAgent.class.getName());
    public static final DotName MCP_CLIENT_AGENT = DotName.createSimple(AGENTIC_PACKAGE + ".McpClientAgent");
    public static final DotName MCP_CLIENT_SUPPLIER = DotName.createSimple(AGENTIC_PACKAGE + ".McpClientSupplier");

    public static final List<DotName> ALL_AGENT_ANNOTATIONS = List.of(AGENT, HUMAN_IN_THE_LOOP_AGENT, SUPERVISOR_AGENT,
            SEQUENCE_AGENT, PARALLEL_AGENT, PARALLEL_MAPPER_AGENT, LOOP_AGENT, CONDITIONAL_AGENT, PLANNER_AGENT, A2A_AGENT,
            MCP_CLIENT_AGENT);
    public static final List<DotName> AGENT_ANNOTATIONS_WITH_SUB_AGENTS = List.of(SUPERVISOR_AGENT, SEQUENCE_AGENT,
            PARALLEL_AGENT, PARALLEL_MAPPER_AGENT, LOOP_AGENT, CONDITIONAL_AGENT, PLANNER_AGENT);

    public static final DotName CHAT_MODEL_SUPPLIER = DotName.createSimple(ChatModelSupplier.class.getName());
    public static final DotName AGENTIC_SCOPE = DotName.createSimple(AgenticScope.class);
    public static final DotName INVOCATION_PARAMETERS = DotName.createSimple(InvocationParameters.class);
    public static final DotName RESULT_WITH_AGENTIC_SCOPE = DotName.createSimple(ResultWithAgenticScope.class);

    public static final DotName ACTIVATION_CONDITION = DotName.createSimple(ActivationCondition.class.getName());
    public static final DotName AGENT_LISTENER = DotName.createSimple(AgentListener.class.getName());
    public static final DotName AGENT_LISTENER_SUPPLIER = DotName.createSimple(AgentListenerSupplier.class.getName());
    public static final DotName CHAT_MEMORY_PROVIDER_SUPPLIER = DotName
            .createSimple(ChatMemoryProviderSupplier.class.getName());
    public static final DotName CHAT_MEMORY_SUPPLIER = DotName
            .createSimple(ChatMemorySupplier.class.getName());
    public static final DotName CONTENT_RETRIEVER_SUPPLIER = DotName
            .createSimple(ContentRetrieverSupplier.class.getName());
    public static final DotName BEFORE_CALL = DotName
            .createSimple(BeforeCall.class.getName());
    public static final DotName ERROR_HANDLER = DotName
            .createSimple(ErrorHandler.class.getName());
    public static final DotName ERROR_CONTEXT = DotName
            .createSimple(ErrorContext.class.getName());
    public static final DotName ERROR_RECOVERY_RESULT = DotName
            .createSimple(ErrorRecoveryResult.class.getName());
    public static final DotName EXIT_CONDITION = DotName
            .createSimple(ExitCondition.class.getName());
    public static final DotName HUMAN_IN_THE_LOOP = DotName
            .createSimple(HumanInTheLoop.class.getName());
    public static final DotName OUTPUT = DotName
            .createSimple(Output.class.getName());
    public static final DotName PARALLEL_EXECUTOR = DotName
            .createSimple(ParallelExecutor.class.getName());
    public static final DotName RETRIEVAL_AUGMENTER_SUPPLIER = DotName
            .createSimple(RetrievalAugmentorSupplier.class.getName());
    public static final DotName TOOL_PROVIDER_SUPPLIER = DotName
            .createSimple(ToolProviderSupplier.class.getName());
    public static final DotName TOOL_SUPPLIER = DotName
            .createSimple(ToolsSupplier.class.getName());
    public static final DotName TOOL_SEARCH_STRATEGY_SUPPLIER = DotName
            .createSimple(ToolSearchStrategySupplier.class);
    public static final DotName HALLUCINATED_TOOL_NAME_STRATEGY_SUPPLIER = DotName
            .createSimple(HallucinatedToolNameStrategySupplier.class);
    public static final DotName TOOL_EXECUTION_REQUEST = DotName.createSimple(ToolExecutionRequest.class);
    public static final DotName TOOL_EXECUTION_RESULT_MESSAGE = DotName.createSimple(ToolExecutionResultMessage.class);
    public static final DotName STREAMING_CHAT_MODEL_SUPPLIER = DotName
            .createSimple(AGENTIC_PACKAGE + ".StreamingChatModelSupplier");
    public static final DotName SYSTEM_MESSAGE_PROVIDER_SUPPLIER = DotName
            .createSimple(AGENTIC_PACKAGE + ".SystemMessageProviderSupplier");
    public static final DotName USER_MESSAGE_PROVIDER_SUPPLIER = DotName
            .createSimple(AGENTIC_PACKAGE + ".UserMessageProviderSupplier");
    public static final DotName PLANNER_SUPPLIER = DotName
            .createSimple(AGENTIC_PACKAGE + ".PlannerSupplier");
    public static final DotName SUPERVISOR_REQUEST = DotName
            .createSimple(AGENTIC_PACKAGE + ".SupervisorRequest");
    public static final DotName A2A_CLIENT_CUSTOMIZER = DotName
            .createSimple(AGENTIC_PACKAGE + ".A2AClientCustomizer");
    public static final DotName DECISION_MODEL_SUPPLIER = DotName
            .createSimple(AGENTIC_PACKAGE + ".DecisionModelSupplier");
    public static final DotName DECISION_THRESHOLD_SUPPLIER = DotName
            .createSimple(AGENTIC_PACKAGE + ".DecisionThresholdSupplier");
    public static final DotName THRESHOLD_CONTEXT = DotName
            .createSimple("dev.langchain4j.service.decision.ThresholdContext");

    /**
     * The annotations of the static helper methods of an agent, that langchain4j-agentic invokes while creating or
     * running the agent.
     */
    public static final List<DotName> ALL_HELPER_ANNOTATIONS = List.of(
            // suppliers
            CHAT_MODEL_SUPPLIER, STREAMING_CHAT_MODEL_SUPPLIER, CHAT_MEMORY_SUPPLIER, CHAT_MEMORY_PROVIDER_SUPPLIER,
            CONTENT_RETRIEVER_SUPPLIER, RETRIEVAL_AUGMENTER_SUPPLIER, TOOL_SUPPLIER, TOOL_PROVIDER_SUPPLIER,
            TOOL_SEARCH_STRATEGY_SUPPLIER, HALLUCINATED_TOOL_NAME_STRATEGY_SUPPLIER,
            AGENT_LISTENER_SUPPLIER, SYSTEM_MESSAGE_PROVIDER_SUPPLIER, USER_MESSAGE_PROVIDER_SUPPLIER,
            MCP_CLIENT_SUPPLIER, PLANNER_SUPPLIER, A2A_SERVER_URL_SUPPLIER, PARALLEL_EXECUTOR, DECISION_MODEL_SUPPLIER,
            DECISION_THRESHOLD_SUPPLIER,
            // workflow helpers
            EXIT_CONDITION, ACTIVATION_CONDITION, OUTPUT, BEFORE_CALL, ERROR_HANDLER, SUPERVISOR_REQUEST,
            A2A_CLIENT_CUSTOMIZER);

    public static final DotName SKILLS = DotName.createSimple("io.quarkiverse.langchain4j.skills.Skills");

    public static final DotName CDI_BEAN = DotName.createSimple("io.quarkiverse.langchain4j.agentic.runtime.CdiBean");

    public static final DotName CONFIG_PROPERTY = DotName.createSimple(ConfigProperty.class);

    /**
     * The types of a {@code @ConfigProperty} parameter whose property may be missing, or is read later: the ones that
     * Quarkus does not validate at startup for an injection point.
     */
    public static final Set<DotName> CONFIG_PROPERTY_CONTAINERS = Set.of(
            DotNames.OPTIONAL, DotNames.OPTIONAL_INT, DotNames.OPTIONAL_LONG, DotNames.OPTIONAL_DOUBLE,
            DotNames.INSTANCE, DotNames.PROVIDER,
            DotName.createSimple(Supplier.class),
            DotName.createSimple(io.smallrye.config.ConfigValue.class),
            DotName.createSimple(org.eclipse.microprofile.config.ConfigValue.class));

    public static final DotName MEMORY_ID = DotName.createSimple(MemoryId.class.getName());

    private AgenticLangChain4jDotNames() {
    }
}
