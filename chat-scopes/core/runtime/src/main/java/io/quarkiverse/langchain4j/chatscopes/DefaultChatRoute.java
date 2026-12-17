package io.quarkiverse.langchain4j.chatscopes;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Applied to a chat route method to mark it as the default route for the entire applicaton.
 * Only one default route is allowed per application
 *
 * If you use this annotation, you do not have to declare a @ChatRoute annotation on the method.
 *
 * If clients do not specify an initial route when starting a session, the default route will be used.
 */
@Target({ ElementType.METHOD })
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DefaultChatRoute {

}
