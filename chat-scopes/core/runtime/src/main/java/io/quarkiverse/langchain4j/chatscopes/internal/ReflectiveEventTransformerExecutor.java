package io.quarkiverse.langchain4j.chatscopes.internal;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.function.Function;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;

/**
 * Invokes an {@link io.quarkiverse.langchain4j.chatscopes.EventTransformer} method on its CDI bean.
 * <p>
 * The method is validated at build time: it is a public instance method that takes one parameter and returns a value.
 */
public class ReflectiveEventTransformerExecutor implements Function<Object, ChatRouteEvent> {

    private final Class<?> beanClass;
    private final Method method;
    private final String inputEventType;
    private final String outputEventType;

    public ReflectiveEventTransformerExecutor(Class<?> beanClass, Method method) {
        this.beanClass = beanClass;
        this.method = method;

        Parameter parameter = method.getParameters()[0];
        String input = EventTypes.resolve(parameter);
        if (input == null) {
            input = EventTypes.forClass(parameter.getType());
        }
        if (input == null) {
            input = ChatRouteConstants.MESSAGE;
        }
        this.inputEventType = input;

        String output = EventTypes.resolve(method);
        if (output == null) {
            output = EventTypes.forClass(method.getReturnType());
        }
        if (output == null) {
            output = input;
        }
        this.outputEventType = output;
    }

    private static String describe(Class<?> beanClass, Method method) {
        return beanClass.getName() + "::" + method.getName();
    }

    /**
     * @return the event type this transformer accepts
     */
    public String inputEventType() {
        return inputEventType;
    }

    /**
     * @return the class of the event data this transformer accepts
     */
    public Class<?> inputClass() {
        Class<?> type = method.getParameterTypes()[0];
        return type.isPrimitive() ? boxed(type) : type;
    }

    private static Class<?> boxed(Class<?> primitive) {
        if (primitive == boolean.class) {
            return Boolean.class;
        } else if (primitive == char.class) {
            return Character.class;
        } else if (primitive == byte.class) {
            return Byte.class;
        } else if (primitive == short.class) {
            return Short.class;
        } else if (primitive == int.class) {
            return Integer.class;
        } else if (primitive == long.class) {
            return Long.class;
        } else if (primitive == float.class) {
            return Float.class;
        }
        return Double.class;
    }

    @Override
    public ChatRouteEvent apply(Object event) {
        Object result;
        try (InstanceHandle<?> handle = Arc.container().instance(beanClass)) {
            result = method.invoke(handle.get(), event);
        } catch (InvocationTargetException e) {
            throw new UnhandledApplicationException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new InvocationFailure(e);
        }
        if (result == null) {
            return null;
        }
        return new ChatRouteEvent(outputEventType, result);
    }

    @Override
    public String toString() {
        return describe(beanClass, method) + " input: " + inputEventType + " output: " + outputEventType;
    }
}
