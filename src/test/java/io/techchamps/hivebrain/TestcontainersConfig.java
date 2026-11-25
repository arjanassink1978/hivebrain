package io.techchamps.hivebrain;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Eén gedeelde Postgres met pgvector voor alle integratietests (Spring cachet de context). */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {

    @Bean
    DatabaseReset databaseReset(JdbcClient jdbc) {
        return new DatabaseReset(jdbc);
    }

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>(
                DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
    }
}
