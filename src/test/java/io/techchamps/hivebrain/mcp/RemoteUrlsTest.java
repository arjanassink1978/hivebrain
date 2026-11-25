package io.techchamps.hivebrain.mcp;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RemoteUrlsTest {

    @Test
    void differentNotationsOfTheSameRepositoryMatch() {
        String expected = "github.com/acme/api";

        assertThat(RemoteUrls.normalize("git@github.com:acme/api.git")).isEqualTo(expected);
        assertThat(RemoteUrls.normalize("https://github.com/acme/api.git")).isEqualTo(expected);
        assertThat(RemoteUrls.normalize("https://user:token@GitHub.com/Acme/API/")).isEqualTo(expected);
        assertThat(RemoteUrls.normalize("ssh://git@github.com/acme/api")).isEqualTo(expected);
    }

    @Test
    void differentRepositoriesDoNotMatch() {
        assertThat(RemoteUrls.normalize("git@github.com:acme/api.git"))
                .isNotEqualTo(RemoteUrls.normalize("git@github.com:acme/web.git"));
        assertThat(RemoteUrls.normalize(null)).isEmpty();
    }
}
