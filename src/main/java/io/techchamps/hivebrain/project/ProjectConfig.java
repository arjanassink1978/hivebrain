package io.techchamps.hivebrain.project;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(LocalRepositoryProperties.class)
public class ProjectConfig {
}
