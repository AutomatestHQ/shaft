package com.shaft.driver;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Package-private reflective invocation bridge backing {@link SHAFT.GUI.SikuliX} so the optional
 * {@code shaft-sikulix} dependency stays decoupled from {@code shaft-engine}.
 */
final class SikuliReflectionSupport {
    private static final String DEPENDENCY = "io.github.shafthq:shaft-sikulix";

    private SikuliReflectionSupport() {
    }

    static Object newInstance(String className, Object... args) {
        return newInstance(className, new Class<?>[]{}, args);
    }

    static Object newInstance(String className, Class<?>[] parameterTypes, Object... args) {
        try {
            Constructor<?> constructor = Class.forName(className).getDeclaredConstructor(parameterTypes);
            return constructor.newInstance(args);
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            throw missingDependency(e);
        } catch (InvocationTargetException e) {
            throw unwrap(e);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "Failed to initialize SHAFT.GUI.SikuliX through optional dependency " + DEPENDENCY + ".", e);
        }
    }

    static Object invoke(Object target, String methodName) {
        return invoke(target, methodName, new Class<?>[]{});
    }

    static Object invoke(Object target, String methodName, Class<?>[] parameterTypes, Object... args) {
        try {
            Method method = target.getClass().getMethod(methodName, parameterTypes);
            return method.invoke(target, args);
        } catch (NoClassDefFoundError e) {
            throw missingDependency(e);
        } catch (InvocationTargetException e) {
            throw unwrap(e);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "Failed to call SHAFT.GUI.SikuliX." + methodName + " through optional dependency " + DEPENDENCY + ".", e);
        }
    }

    private static IllegalStateException missingDependency(Throwable cause) {
        return new IllegalStateException(
                "SHAFT.GUI.SikuliX requires the optional dependency " + DEPENDENCY
                        + ". Add shaft-sikulix to your project dependencies or enable the SikuliX optional module in the project generator.",
                cause);
    }

    private static RuntimeException unwrap(InvocationTargetException exception) {
        Throwable cause = exception.getCause();
        if (cause instanceof NoClassDefFoundError) {
            throw missingDependency(cause);
        }
        if (cause instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        return new IllegalStateException(
                "Failed to execute SHAFT.GUI.SikuliX through optional dependency " + DEPENDENCY + ".", cause);
    }
}
