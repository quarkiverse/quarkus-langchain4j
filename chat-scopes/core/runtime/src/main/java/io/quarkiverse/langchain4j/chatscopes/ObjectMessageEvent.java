package io.quarkiverse.langchain4j.chatscopes;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Sends the result as the built-in {@link ChatRouteConstants#OBJECT_MESSAGE} event, like
 * {@link ChatRouteContext.ResponseChannel#objectMessage(Object)}.
 * <p>
 * Applied to a chat route method, the return value is sent with this event type. Applied to a class, instances
 * returned from a chat route method or passed to {@link ChatRouteContext.ResponseChannel#event(Object)} are sent with
 * this event type.
 *
 * @see EventType
 */
@EventType(ChatRouteConstants.OBJECT_MESSAGE)
@Target({ ElementType.METHOD, ElementType.TYPE, ElementType.PARAMETER })
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ObjectMessageEvent {
}
