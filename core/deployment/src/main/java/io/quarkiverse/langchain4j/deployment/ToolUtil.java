package io.quarkiverse.langchain4j.deployment;

import java.util.Collection;

import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;

public final class ToolUtil {

    private ToolUtil() {
        //Utility class
    }

    /**
     * Checks if a tool class has a tool that is declared in the given class: the tool class is that class, or it
     * inherits the tool from it.
     *
     * @param declaringClassName the name of the class or interface that declares the {@code @Tool} method
     * @param toolClassName the name of the tool class of an AI service
     * @param index the index to look up the class hierarchy in
     * @return true if the tool class has the tools that the declaring class declares, false otherwise
     */
    public static boolean isToolDeclaredInHierarchy(String declaringClassName, String toolClassName, IndexView index) {
        if (declaringClassName.equals(toolClassName)) {
            return true;
        }
        DotName declaringDotName = DotName.createSimple(declaringClassName);
        ClassInfo declaringClass = index.getClassByName(declaringDotName);
        if (declaringClass == null) {
            return false;
        }
        Collection<ClassInfo> descendants;
        if (declaringClass.isInterface()) {
            descendants = index.getAllKnownImplementors(declaringDotName);
        } else {
            descendants = index.getAllKnownSubclasses(declaringDotName);
        }
        for (ClassInfo descendant : descendants) {
            if (descendant.name().toString().equals(toolClassName)) {
                return true;
            }
        }
        return false;
    }
}
