package io.techchamps.hivebrain.project;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Map;

/**
 * Waar de repositories van de projecten op deze machine staan: repositorynaam naar lokaal pad.
 *
 * <pre>
 * hivebrain:
 *   repositories:
 *     webshop-api: /Users/anna/code/webshop-api
 * </pre>
 *
 * Het gedeelde brein kent alleen de naam en de remote-URL; het pad verschilt per teamlid.
 */
@ConfigurationProperties("hivebrain")
public record LocalRepositoryProperties(Map<String, String> repositories) {

    public LocalRepositoryProperties {
        repositories = repositories == null ? Map.of() : Map.copyOf(repositories);
    }
}
