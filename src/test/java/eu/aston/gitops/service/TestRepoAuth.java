package eu.aston.gitops.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

public class TestRepoAuth {

    private static String dockerJson(String host, String body) {
        String json = "{\"auths\":{\"" + host + "\":" + body + "}}";
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    /** docker login writes the host with a scheme; an image name never has one. */
    @Test
    public void testHostIsNormalised() {
        Assertions.assertEquals("vseportal.azurecr.io", RepoService.registryHost("https://vseportal.azurecr.io"));
        Assertions.assertEquals("index.docker.io", RepoService.registryHost("https://index.docker.io/v1/"));
        Assertions.assertEquals("vseportal.azurecr.io", RepoService.registryHost("vseportal.azurecr.io"));
    }

    /**
     * The regression that made every ACR digest check answer 401: credentials were cached under
     * "https://host" while the lookup asks for "host", so no Authorization header was sent.
     */
    @Test
    public void testAuthIsFoundByBareHost() {
        RepoService repoService = new RepoService(null, null);
        repoService.createAuth(dockerJson("https://vseportal.azurecr.io", "{\"auth\":\"dXNlcjpwYXNz\"}"));
        Assertions.assertEquals("dXNlcjpwYXNz", repoService.cachedAuth("vseportal.azurecr.io"));
    }

    /** Without the auth field the pair must still be base64, it goes straight into the header. */
    @Test
    public void testUsernamePasswordIsBase64Encoded() {
        RepoService repoService = new RepoService(null, null);
        repoService.createAuth(dockerJson("https://reg.example.com",
                "{\"username\":\"user\",\"password\":\"pass\"}"));
        Assertions.assertEquals(Base64.getEncoder().encodeToString("user:pass".getBytes(StandardCharsets.UTF_8)),
                repoService.cachedAuth("reg.example.com"));
    }
}
