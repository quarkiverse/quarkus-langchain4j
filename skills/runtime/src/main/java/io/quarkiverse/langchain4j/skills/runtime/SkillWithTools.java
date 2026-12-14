package io.quarkiverse.langchain4j.skills.runtime;

import java.util.ArrayList;
import java.util.List;

import dev.langchain4j.service.tool.AiServiceTool;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import dev.langchain4j.skills.Skill;
import dev.langchain4j.skills.SkillResource;

/**
 * A loaded skill with the tools of its {@code @SkillToolBox}. The tools are handed out as they are, because the skill
 * builders of LangChain4j drop whether a tool requires approval.
 */
final class SkillWithTools implements Skill {

    private final Skill delegate;
    private final List<ToolProvider> toolProviders;

    SkillWithTools(Skill delegate, List<AiServiceTool> tools) {
        this.delegate = delegate;
        this.toolProviders = new ArrayList<>(delegate.toolProviders());
        ToolProviderResult result = ToolProviderResult.builder().addAll(tools).build();
        this.toolProviders.add(new ToolProvider() {
            @Override
            public ToolProviderResult provideTools(ToolProviderRequest request) {
                return result;
            }
        });
    }

    @Override
    public String name() {
        return delegate.name();
    }

    @Override
    public String description() {
        return delegate.description();
    }

    @Override
    public String content() {
        return delegate.content();
    }

    @Override
    public List<SkillResource> resources() {
        return delegate.resources();
    }

    @Override
    public List<ToolProvider> toolProviders() {
        return toolProviders;
    }
}
