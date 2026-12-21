package io.quarkiverse.langchain4j.chatscopes;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares event transformers: methods that take the data of a chat route event and return the data to send instead.
 * <p>
 * Applied to a method, the method is an event transformer. Applied to a class, every public instance method of the
 * class that takes one parameter and returns a value is an event transformer. A transformer can change the event
 * data, and it can also change the event type. Returning {@code null} drops the event.
 * <p>
 * The {@link #value()} names the group the transformer belongs to. An annotation on the method overrides the group
 * of its class. This annotation can also be used as a meta-annotation.
 * <p>
 * The event type a transformer accepts is taken from an {@link EventType} annotation, direct or meta, on its
 * parameter. Without one, it is taken from an {@link EventType} annotation, direct or meta, on the declared parameter
 * class, and defaults to {@link ChatRouteConstants#MESSAGE}. An event type annotation on the method only describes
 * the event type the transformer produces. Without one, the produced event type is taken from the declared return
 * class, and defaults to the event type the transformer accepts. For example:
 *
 * <pre>
 * &#64;EventTransformer("html")
 * public class HtmlTransformers {
 *     &#64;MessageEvent
 *     public String toHtml(&#64;MessageEvent String markdown) {
 *         return render(markdown);
 *     }
 * }
 * </pre>
 *
 * Classes declaring event transformers are CDI beans. Their default scope is {@link jakarta.inject.Singleton}.
 */
@Target({ ElementType.METHOD, ElementType.TYPE, ElementType.ANNOTATION_TYPE })
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface EventTransformer {
    /**
     * The default group, applied by default, see the {@code quarkus.chatroutes.transformers} configuration
     * property.
     */
    String GLOBAL = "_global";

    String value() default GLOBAL;
}
