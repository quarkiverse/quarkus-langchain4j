package io.quarkiverse.langchain4j.deployment;

import static dev.langchain4j.service.IllegalConfigurationException.illegalConfiguration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.MethodParameterInfo;
import org.jboss.jandex.Type;

import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.service.IllegalConfigurationException;
import io.quarkiverse.langchain4j.deployment.items.MethodRequiringToolApprovalBuildItem;
import io.quarkiverse.langchain4j.deployment.items.ToolMethodBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem.ValidationErrorBuildItem;
import io.quarkus.arc.processor.BuiltinScope;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;

/**
 * Validates at build time what an AI service needs so that its invocations can suspend for the approval of tool calls.
 * <p>
 * The build knows the {@code @Tool} methods that require approval and which AI service methods use them, so it can
 * check the methods one by one. What only the application knows when it runs is checked when the AI service is
 * created: whether its tool call policy can require approval, and the tools of tool providers, such as MCP servers.
 */
public class ToolApprovalProcessor {

    private static final DotName INVOCATION_PARAMETERS = DotName.createSimple(InvocationParameters.class);
    private static final Type STRING = Type.create(DotName.createSimple(String.class), Type.Kind.CLASS);
    private static final DotName CHAT_REQUEST_PARAMETERS = DotName.createSimple(ChatRequestParameters.class);

    @BuildStep
    void validateToolApproval(CombinedIndexBuildItem indexBuildItem, List<DeclarativeAiServiceBuildItem> aiServices,
            List<ToolMethodBuildItem> toolMethods,
            List<MethodRequiringToolApprovalBuildItem> methodsRequiringToolApproval,
            BuildProducer<ValidationErrorBuildItem> validationErrors) {
        // the names of the tools that require approval, by the class that declares them
        Map<String, List<String>> toolsRequiringApproval = new HashMap<>();
        for (ToolMethodBuildItem toolMethod : toolMethods) {
            if (toolMethod.getToolMethodCreateInfo().requiresApproval()) {
                List<String> names = toolsRequiringApproval.get(toolMethod.getDeclaringClassName());
                if (names == null) {
                    names = new ArrayList<>();
                    toolsRequiringApproval.put(toolMethod.getDeclaringClassName(), names);
                }
                names.add(toolMethod.getToolMethodCreateInfo().toolSpecification().name());
            }
        }

        // what other extensions say requires approval, by AI service method
        Map<String, String> otherToolsRequiringApproval = new HashMap<>();
        for (MethodRequiringToolApprovalBuildItem item : methodsRequiringToolApproval) {
            otherToolsRequiringApproval.putIfAbsent(methodId(item.getMethod()), item.getTools());
        }

        IndexView index = indexBuildItem.getIndex();
        for (DeclarativeAiServiceBuildItem aiService : aiServices) {
            try {
                validate(aiService, toolsRequiringApproval, otherToolsRequiringApproval, index);
            } catch (IllegalConfigurationException e) {
                validationErrors.produce(new ValidationErrorBuildItem(e));
            }
        }
    }

    private static String methodId(MethodInfo method) {
        return method.declaringClass().name() + "#" + method.name() + method.descriptor();
    }

    private static void validate(DeclarativeAiServiceBuildItem aiService, Map<String, List<String>> toolsRequiringApproval,
            Map<String, String> otherToolsRequiringApproval, IndexView index) {
        ClassInfo serviceClass = aiService.getServiceClassInfo();
        Set<String> serviceToolClasses = new HashSet<>();
        for (ClassInfo toolClass : aiService.getToolClassInfos()) {
            serviceToolClasses.add(toolClass.name().toString());
        }

        List<MethodInfo> resumeMethods = new ArrayList<>();
        List<MethodInfo> suspendingMethods = new ArrayList<>();
        MethodInfo suspendingMethod = null;
        String suspendingTool = null;
        // the methods that the AI service inherits can suspend and resume too
        for (MethodInfo method : AiServicesProcessor.methodsToImplement(serviceClass, !serviceClass.isInterface(), index)) {
            if (isResumeMethod(method)) {
                validateResumeMethod(method);
                resumeMethods.add(method);
                continue;
            }
            String toolRequiringApproval = toolRequiringApproval(method, serviceToolClasses, toolsRequiringApproval, index);
            if (toolRequiringApproval != null) {
                toolRequiringApproval = "the tool '" + toolRequiringApproval + "'";
            } else {
                toolRequiringApproval = otherToolsRequiringApproval.get(methodId(method));
            }
            if (toolRequiringApproval == null) {
                continue;
            }
            if (!canReturnSuspension(method.returnType())) {
                throw illegalConfiguration(
                        "The AI service method '%s#%s' can call %s, which requires approval, so its invocation "
                                + "can suspend, but it returns %s, which cannot carry the tool calls to approve. Return "
                                + "Result<T>, TokenStream, or Multi<ChatEvent>",
                        serviceClass.name(), method.name(), toolRequiringApproval, method.returnType());
            }
            suspendingMethods.add(method);
            if (suspendingMethod == null) {
                suspendingMethod = method;
                suspendingTool = toolRequiringApproval;
            }
        }

        if (suspendingMethod == null) {
            return;
        }
        if (resumeMethods.isEmpty()) {
            throw illegalConfiguration(
                    "The AI service method '%s#%s' can call %s, which requires approval, so its invocation can "
                            + "suspend, but the AI service has no method to resume a suspended invocation: add a method that "
                            + "takes a ToolApprovalResponse, for example 'Result<String> resume(@MemoryId Object "
                            + "memoryId, ToolApprovalResponse response)'",
                    serviceClass.name(), suspendingMethod.name(), suspendingTool);
        }
        if (aiService.getChatMemoryProviderSupplierClassDotName() == null) {
            throw illegalConfiguration(
                    "The AI service '%s' can call %s, which requires approval, but it has no chat memory: the "
                            + "chat memory keeps the tool calls that wait for approval until the invocation is resumed",
                    serviceClass.name(), suspendingTool);
        }
        if (BuiltinScope.REQUEST.getName().equals(aiService.getCdiScope())) {
            throw illegalConfiguration(
                    "The AI service '%s' can call %s, which requires approval, so its invocation can suspend, but it is "
                            + "request scoped%s: a request scoped AI service clears its chat memory when the request ends, "
                            + "and with it the tool calls that wait for approval, so the invocation could not be resumed "
                            + "in a later request. Give the AI service a scope that lives until the invocation is "
                            + "resumed, such as @ApplicationScoped or @SessionScoped",
                    serviceClass.name(), suspendingTool,
                    serviceClass.hasDeclaredAnnotation(BuiltinScope.REQUEST.getName()) ? ""
                            : " (the default for an AI service without a scope annotation)");
        }
        // the response format and the output guardrails of the method that suspended apply when it is resumed, so
        // the resume method must return what they produce
        for (MethodInfo method : suspendingMethods) {
            boolean resumable = false;
            for (MethodInfo resumeMethod : resumeMethods) {
                if (contentType(resumeMethod.returnType()).equals(contentType(method.returnType()))) {
                    resumable = true;
                    break;
                }
            }
            if (!resumable) {
                throw illegalConfiguration(
                        "The AI service method '%s#%s' can suspend for the approval of tool calls and returns %s, but no "
                                + "method of the AI service that takes a ToolApprovalResponse returns the same type: a "
                                + "resume method returns what the method that suspended returns, in any mode (Result<T> "
                                + "for a value, and for text also TokenStream or Multi<ChatEvent>)",
                        serviceClass.name(), method.name(), method.returnType());
            }
        }
    }

    private static boolean isResumeMethod(MethodInfo method) {
        for (Type parameterType : method.parameterTypes()) {
            if (LangChain4jDotNames.TOOL_APPROVAL_RESPONSE.equals(parameterType.name())) {
                return true;
            }
        }
        return false;
    }

    /**
     * A resume method continues the conversation that the chat memory holds: besides the response, it only takes what
     * identifies the conversation and what is not kept with a suspended invocation, such as the name of the model to
     * continue with.
     */
    private static void validateResumeMethod(MethodInfo method) {
        int responses = 0;
        for (MethodParameterInfo parameter : method.parameters()) {
            DotName type = parameter.type().name();
            if (LangChain4jDotNames.TOOL_APPROVAL_RESPONSE.equals(type)) {
                responses++;
            } else if (!parameter.hasAnnotation(LangChain4jDotNames.MEMORY_ID)
                    && !parameter.hasAnnotation(LangChain4jDotNames.MODEL_NAME) && !INVOCATION_PARAMETERS.equals(type)
                    && !CHAT_REQUEST_PARAMETERS.equals(type)) {
                throw illegalConfiguration(
                        "The AI service method '%s#%s' resumes a suspended invocation, so besides the ToolApprovalResponse it "
                                + "can only take a @MemoryId, a @ModelName, InvocationParameters and ChatRequestParameters, "
                                + "but it takes "
                                + "'%s'",
                        method.declaringClass().name(), method.name(), parameter.name());
            }
        }
        if (responses > 1) {
            throw illegalConfiguration("The AI service method '%s#%s' takes more than one ToolApprovalResponse",
                    method.declaringClass().name(), method.name());
        }
        if (!canReturnSuspension(method.returnType())) {
            throw illegalConfiguration(
                    "The AI service method '%s#%s' resumes a suspended invocation, which can suspend again, but it returns %s, "
                            + "which cannot carry the tool calls to approve. Return Result<T>, TokenStream, or "
                            + "Multi<ChatEvent>",
                    method.declaringClass().name(), method.name(), method.returnType());
        }
    }

    /**
     * The name of a tool that requires approval among the tools the method gives the model: the ones of its
     * {@code @ToolBox} if it has one, the ones of the AI service otherwise, and the ones of its {@code @SkillToolBox}es.
     * {@code null} when there is none.
     */
    private static String toolRequiringApproval(MethodInfo method, Set<String> serviceToolClasses,
            Map<String, List<String>> toolsRequiringApproval, IndexView index) {
        Set<String> toolClasses = new HashSet<>(serviceToolClasses);
        AnnotationInstance toolBox = method.declaredAnnotation(AiServicesProcessor.TOOLBOX);
        if (toolBox != null) {
            toolClasses = new HashSet<>();
            AnnotationValue value = toolBox.value();
            if (value != null) {
                for (Type toolClass : value.asClassArray()) {
                    toolClasses.add(toolClass.name().toString());
                }
            }
        }
        for (Set<DotName> skillToolClasses : SkillToolBoxProcessor.skillToolClasses(method).values()) {
            for (DotName skillToolClass : skillToolClasses) {
                toolClasses.add(skillToolClass.toString());
            }
        }
        for (String toolClass : toolClasses) {
            // a tool class also has the tools that it inherits
            for (Map.Entry<String, List<String>> declared : toolsRequiringApproval.entrySet()) {
                if (ToolUtil.isToolDeclaredInHierarchy(declared.getKey(), toolClass, index)) {
                    return declared.getValue().get(0);
                }
            }
        }
        return null;
    }

    /**
     * What an invocation that can suspend returns, without the mode around it: {@code T} of {@code Result<T>}, and text
     * for a streamed result.
     */
    private static Type contentType(Type returnType) {
        if (LangChain4jDotNames.RESULT.equals(returnType.name()) && returnType.kind() == Type.Kind.PARAMETERIZED_TYPE) {
            return returnType.asParameterizedType().arguments().get(0);
        }
        return STRING;
    }

    /**
     * Whether a method with this return type can return a suspended invocation.
     */
    static boolean canReturnSuspension(Type returnType) {
        DotName name = returnType.name();
        if (LangChain4jDotNames.RESULT.equals(name) || LangChain4jDotNames.TOKEN_STREAM.equals(name)) {
            return true;
        }
        if ((DotNames.MULTI.equals(name) || DotNames.FLOW_PUBLISHER.equals(name))
                && returnType.kind() == Type.Kind.PARAMETERIZED_TYPE) {
            return LangChain4jDotNames.CHAT_EVENT.equals(returnType.asParameterizedType().arguments().get(0).name());
        }
        return false;
    }
}
