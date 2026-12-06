package eu.aston.gitops.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Set;

public class TestImageDigests {

    private static final String INDEX_DIGEST = "sha256:af49f53082f2eaaba92baeded0fc5514f6505b06d4c1545436436c677040b4bc";
    private static final String AMD64_DIGEST = "sha256:812abf9773c43cf8aa25e476d309d4dc17c83730c7c7748650a0d8a1f1a3cca3";
    private static final String ARM64_DIGEST = "sha256:d16fe2087dbe267390e5be2c1c045b966775a779fbb2ff93884b14f574614e1e";

    /** What buildx produces: the registry reports the index digest, the pod runs a platform manifest. */
    private static final String OCI_INDEX = """
            {
              "mediaType": "application/vnd.oci.image.index.v1+json",
              "manifests": [
                {"mediaType": "application/vnd.oci.image.manifest.v1+json",
                 "digest": "%s", "platform": {"architecture": "amd64", "os": "linux"}},
                {"mediaType": "application/vnd.oci.image.manifest.v1+json",
                 "digest": "%s", "platform": {"architecture": "arm64", "os": "linux"}}
              ]
            }
            """.formatted(AMD64_DIGEST, ARM64_DIGEST);

    private static final String PLAIN_MANIFEST = """
            {
              "mediaType": "application/vnd.docker.distribution.manifest.v2+json",
              "config": {"digest": "sha256:cafe"},
              "layers": [{"digest": "sha256:beef"}]
            }
            """;

    /**
     * The regression that deleted pods across the cluster: a pod running the amd64 manifest was
     * compared against the index digest, never matched, and was deleted on every run.
     */
    @Test
    public void testIndexDigestIncludesPlatformManifests() {
        Set<String> digests = RepoService.collectDigests(INDEX_DIGEST, OCI_INDEX);
        Assertions.assertTrue(digests.contains(INDEX_DIGEST), "index digest");
        Assertions.assertTrue(digests.contains(AMD64_DIGEST), "amd64 pod counts as up to date");
        Assertions.assertTrue(digests.contains(ARM64_DIGEST), "arm64 pod counts as up to date");
        Assertions.assertEquals(3, digests.size());
    }

    @Test
    public void testPlainManifestIsASingleDigest() {
        Set<String> digests = RepoService.collectDigests(INDEX_DIGEST, PLAIN_MANIFEST);
        Assertions.assertEquals(Set.of(INDEX_DIGEST), digests, "config/layer digests must not count");
    }

    @Test
    public void testOutdatedPodIsStillDetected() {
        Set<String> digests = RepoService.collectDigests(INDEX_DIGEST, OCI_INDEX);
        Assertions.assertFalse(digests.contains("sha256:0000000000000000000000000000000000000000000000000000000000000000"),
                "a pod on an old image is still out of date");
    }

    @Test
    public void testUnreadableBodyKeepsHeaderDigest() {
        Set<String> digests = RepoService.collectDigests(INDEX_DIGEST, "not json at all");
        Assertions.assertEquals(Set.of(INDEX_DIGEST), digests);
    }

    @Test
    public void testNoHeaderNoBody() {
        Assertions.assertTrue(RepoService.collectDigests(null, "").isEmpty(),
                "unknown state must be empty, never a reason to reload");
    }
}
