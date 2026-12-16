package io.quarkiverse.langchain4j.chatscopes;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * When applied to a class, it specifies what the event type will be when the class is returned as a result
 * of a chat route method, or if ResponseChannel.event(Object) is called.
 *
 * This can also be applied to a chat route method to specify the event type to use for the return value of the method.
 *
 * It can also be used as a meta-annotation: when applied to another annotation, any chat route method or class
 * annotated with that annotation uses its event type. For example:
 *
 * <pre>
 * &#64;EventType("error")
 * &#64;Retention(RetentionPolicy.RUNTIME)
 * &#64;Target({ ElementType.METHOD, ElementType.TYPE })
 * public &#64;interface ErrorEvent {
 * }
 * </pre>
 *
 * The event type is taken from the chat route method first, then from the class of the returned value.
 *
 * On the parameter of an {@link EventTransformer} method, it specifies which event type the transformer accepts.
 */
@Target({ ElementType.METHOD, ElementType.TYPE, ElementType.PARAMETER, ElementType.ANNOTATION_TYPE })
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface EventType {
    String value();
}
