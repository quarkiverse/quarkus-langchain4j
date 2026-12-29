package io.quarkiverse.langchain4j.skills;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Container of the repeatable {@link SkillToolBox}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface SkillToolBoxes {

    SkillToolBox[] value();
}
