package io.quarkiverse.langchain4j.skills.deployment;

import java.util.ArrayList;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.skills.DefaultFileSystemSkill;
import dev.langchain4j.skills.Skill;
import dev.langchain4j.skills.Skills;
import io.quarkiverse.langchain4j.runtime.skills.SkillsConfigurator;
import io.quarkiverse.langchain4j.skills.runtime.SkillsToolProvider;

/**
 * Hands out the loaded skills, with {@link SkillScopedToolsTest.ScopedTools} attached to {@code foobar-skill}. It wraps
 * the provider of all the skills in a {@link SkillsToolProvider}, as the default configurator does.
 */
@ApplicationScoped
public class ScopedToolsConfigurator implements SkillsConfigurator {

    static final String SKILL_WITH_TOOLS = "foobar-skill";

    @Inject
    SkillsToolProvider skillsToolProvider;

    @Override
    public ToolProvider createToolProvider(List<String> skillNames) {
        List<Skill> skills = withScopedTools(skillNames);
        if (skillNames.isEmpty()) {
            return new SkillsToolProvider(Skills.from(skills).toolProvider(), Skills.from(skills), skills);
        }
        return Skills.from(skills).toolProvider();
    }

    @Override
    public String formatAvailableSkills(List<String> skillNames) {
        return Skills.from(withScopedTools(skillNames)).formatAvailableSkills();
    }

    private List<Skill> withScopedTools(List<String> skillNames) {
        List<Skill> result = new ArrayList<>();
        for (Skill skill : skillsToolProvider.getAllSkills()) {
            if (!skillNames.isEmpty() && !skillNames.contains(skill.name())) {
                continue;
            }
            if (skill instanceof DefaultFileSystemSkill fileSystemSkill && SKILL_WITH_TOOLS.equals(skill.name())) {
                result.add(fileSystemSkill.toBuilder().tools(new SkillScopedToolsTest.ScopedTools()).build());
            } else {
                result.add(skill);
            }
        }
        return result;
    }
}
