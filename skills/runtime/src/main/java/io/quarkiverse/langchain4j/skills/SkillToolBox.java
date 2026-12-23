package io.quarkiverse.langchain4j.skills;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the tools that a skill exposes to an AI service method once the model activated the skill.
 * <p>
 * The tools are only offered after {@code activate_skill} was called for the skill, and only to the annotated method.
 * The skill has to be one of the skills of the method, see {@link Skills}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Repeatable(SkillToolBoxes.class)
public @interface SkillToolBox {

    /**
     * The name of the skill.
     */
    String skill();

    /**
     * The beans with the {@code @Tool} methods that the skill exposes.
     */
    Class<?>[] tools();
}
