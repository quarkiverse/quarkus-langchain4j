package io.quarkiverse.langchain4j.deployment;

import static dev.langchain4j.service.IllegalConfigurationException.illegalConfiguration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.Type;

import dev.langchain4j.service.IllegalConfigurationException;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem.ValidationErrorBuildItem;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;

/**
 * Validates the {@code @SkillToolBox} annotations. Which skills exist is only known when the application runs, but the
 * skills that a method lists and the tool classes are known to the build.
 */
public class SkillToolBoxProcessor {

    @BuildStep
    void validateSkillToolBoxes(CombinedIndexBuildItem indexBuildItem, List<DeclarativeAiServiceBuildItem> aiServices,
            List<SkipToolBoxProcessingBuildItem> skippedMethods,
            BuildProducer<ValidationErrorBuildItem> validationErrors) {
        IndexView index = indexBuildItem.getIndex();
        try {
            for (DotName annotation : List.of(LangChain4jDotNames.SKILL_TOOL_BOX, LangChain4jDotNames.SKILL_TOOL_BOXES)) {
                for (AnnotationInstance instance : index.getAnnotations(annotation)) {
                    if (instance.target().kind() == AnnotationTarget.Kind.METHOD) {
                        validateSupported(instance.target().asMethod(), skippedMethods);
                    }
                }
            }
            for (DeclarativeAiServiceBuildItem aiService : aiServices) {
                ClassInfo serviceClass = aiService.getServiceClassInfo();
                for (MethodInfo method : AiServicesProcessor.methodsToImplement(serviceClass, !serviceClass.isInterface(),
                        index)) {
                    validate(aiService, method, index);
                }
            }
        } catch (IllegalConfigurationException e) {
            validationErrors.produce(new ValidationErrorBuildItem(e));
        }
    }

    /**
     * The tool classes of the {@code @SkillToolBox} annotations of the method, by skill name.
     */
    static Map<String, Set<DotName>> skillToolClasses(MethodInfo method) {
        List<AnnotationInstance> skillToolBoxes = new ArrayList<>();
        AnnotationInstance single = method.declaredAnnotation(LangChain4jDotNames.SKILL_TOOL_BOX);
        if (single != null) {
            skillToolBoxes.add(single);
        }
        AnnotationInstance container = method.declaredAnnotation(LangChain4jDotNames.SKILL_TOOL_BOXES);
        if (container != null) {
            skillToolBoxes.addAll(List.of(container.value().asNestedArray()));
        }

        Map<String, Set<DotName>> result = new LinkedHashMap<>();
        for (AnnotationInstance skillToolBox : skillToolBoxes) {
            String skill = skillToolBox.value("skill").asString();
            Set<DotName> toolClasses = result.get(skill);
            if (toolClasses == null) {
                toolClasses = new LinkedHashSet<>();
                result.put(skill, toolClasses);
            }
            for (Type toolClass : skillToolBox.value("tools").asClassArray()) {
                toolClasses.add(toolClass.name());
            }
        }
        return result;
    }

    private static void validateSupported(MethodInfo method, List<SkipToolBoxProcessingBuildItem> skippedMethods) {
        for (SkipToolBoxProcessingBuildItem skipped : skippedMethods) {
            if (skipped.getPredicate().test(method)) {
                throw illegalConfiguration("@SkillToolBox is only supported on the methods of an AI service, not on the "
                        + "agent method '%s#%s'", method.declaringClass().name(), method.name());
            }
        }
    }

    private static void validate(DeclarativeAiServiceBuildItem aiService, MethodInfo method, IndexView index) {
        Map<String, Set<DotName>> skillToolClasses = skillToolClasses(method);
        if (skillToolClasses.isEmpty()) {
            return;
        }
        DotName serviceName = aiService.getServiceClassInfo().name();

        List<String> skillNames = aiService.getSkillNames();
        AnnotationInstance methodSkills = method.declaredAnnotation(LangChain4jDotNames.SKILLS);
        if (methodSkills != null) {
            AnnotationValue value = methodSkills.value();
            skillNames = value == null ? List.of() : List.of(value.asStringArray());
        }
        if (skillNames == null) {
            throw illegalConfiguration("The AI service method '%s#%s' uses @SkillToolBox, which requires @Skills on the "
                    + "method or on the AI service", serviceName, method.name());
        }
        for (String skill : skillToolClasses.keySet()) {
            if (!skillNames.isEmpty() && !skillNames.contains(skill)) {
                throw illegalConfiguration("@SkillToolBox refers to skill '%s', which is not one of the @Skills %s of the "
                        + "AI service method '%s#%s'", skill, skillNames, serviceName, method.name());
            }
        }

        validateToolNames(aiService, method, skillToolClasses, index);
    }

    /**
     * The model gets the tools of an activated skill together with the other tools of the method, so their names must
     * differ. The same tool class can belong to several skills.
     */
    private static void validateToolNames(DeclarativeAiServiceBuildItem aiService, MethodInfo method,
            Map<String, Set<DotName>> skillToolClasses, IndexView index) {
        Set<DotName> regularToolClasses = new LinkedHashSet<>();
        for (ClassInfo toolClass : aiService.getToolClassInfos()) {
            regularToolClasses.add(toolClass.name());
        }
        // the class of a class-based AI service can declare tools too
        regularToolClasses.add(aiService.getServiceClassInfo().name());
        AnnotationInstance toolBox = method.declaredAnnotation(AiServicesProcessor.TOOLBOX);
        if (toolBox != null && toolBox.value() != null) {
            for (Type toolClass : toolBox.value().asClassArray()) {
                regularToolClasses.add(toolClass.name());
            }
        }
        Map<String, DotName> regularTools = new HashMap<>();
        for (DotName toolClass : regularToolClasses) {
            for (String toolName : AiServicesProcessor.gatherToolNames(index.getClassByName(toolClass), index)) {
                regularTools.put(toolName, toolClass);
            }
        }

        Map<String, DotName> skillTools = new HashMap<>();
        for (Map.Entry<String, Set<DotName>> entry : skillToolClasses.entrySet()) {
            for (DotName toolClass : entry.getValue()) {
                for (String toolName : AiServicesProcessor.gatherToolNames(index.getClassByName(toolClass), index)) {
                    DotName other = regularTools.get(toolName);
                    if (other == null) {
                        other = skillTools.put(toolName, toolClass);
                        if (toolClass.equals(other)) {
                            other = null;
                        }
                    }
                    if (other != null) {
                        throw illegalConfiguration("Duplicate tool name '%s' found in the tools of the AI service method "
                                + "'%s#%s': the tool of the skill '%s' in '%s' has the same name as the one in '%s'",
                                toolName, aiService.getServiceClassInfo().name(), method.name(), entry.getKey(), toolClass,
                                other);
                    }
                }
            }
        }
    }
}
