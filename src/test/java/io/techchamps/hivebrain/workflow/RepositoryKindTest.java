package io.techchamps.hivebrain.workflow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class RepositoryKindTest {

    @TempDir
    Path dir;

    @Test
    void aPomMeansJavaAndAPackageJsonMeansFrontend() throws IOException {
        assertThat(RepositoryKind.detect(dir)).isEqualTo(RepositoryKind.JAVA);   // onbekend: Java

        Files.writeString(dir.resolve("package.json"), "{}");
        assertThat(RepositoryKind.detect(dir)).isEqualTo(RepositoryKind.FRONTEND);

        Files.writeString(dir.resolve("pom.xml"), "<project/>");
        assertThat(RepositoryKind.detect(dir)).isEqualTo(RepositoryKind.JAVA);   // beide: Java wint
    }

    @Test
    void aFrontendHasAShorterPipelineAndItsOwnSkills() {
        assertThat(RepositoryKind.FRONTEND.pipeline()).containsExactly(Phase.DESIGN, Phase.CODE, Phase.UNIT);
        assertThat(RepositoryKind.JAVA.pipeline()).isEqualTo(Phase.pipeline());

        assertThat(RepositoryKind.FRONTEND.skill(Phase.CODE)).isEqualTo("frontend-coding");
        assertThat(RepositoryKind.FRONTEND.skill(Phase.UNIT)).isEqualTo("frontend-unit-tests");
        assertThat(RepositoryKind.FRONTEND.skill(Phase.DESIGN)).isEqualTo("functional-design");
        assertThat(RepositoryKind.JAVA.skill(Phase.CODE)).isEqualTo("java-coding");
    }
}
