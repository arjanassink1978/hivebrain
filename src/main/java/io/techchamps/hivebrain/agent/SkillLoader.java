package io.techchamps.hivebrain.agent;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Laadt skills (markdown) uit {@code resources/skills}; de skills horen bij deze repository. */
@Component
public class SkillLoader {

    public String load(String name) {
        try (var in = new ClassPathResource("skills/" + name + ".md").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Skill niet gevonden: " + name, e);
        }
    }
}
