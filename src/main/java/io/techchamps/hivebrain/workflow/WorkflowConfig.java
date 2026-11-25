package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.agent.AgentRuntime;
import io.techchamps.hivebrain.agent.ClaudeCodeRuntime;
import io.techchamps.hivebrain.build.MavenRunner;
import io.techchamps.hivebrain.build.NpmRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
@EnableConfigurationProperties(WorkflowProperties.class)
public class WorkflowConfig {

    @Bean
    @ConditionalOnMissingBean
    AgentRuntime agentRuntime(WorkflowProperties properties) {
        return new ClaudeCodeRuntime(properties.executable(), Duration.ofMinutes(properties.agentTimeoutMinutes()));
    }

    @Bean
    @ConditionalOnMissingBean
    NpmRunner npmRunner(WorkflowProperties properties) {
        return new NpmRunner(Duration.ofMinutes(properties.buildTimeoutMinutes()));
    }

    @Bean
    @ConditionalOnMissingBean
    MavenRunner mavenRunner(WorkflowProperties properties) {
        return new MavenRunner(Duration.ofMinutes(properties.buildTimeoutMinutes()));
    }
}
