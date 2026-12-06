package eu.aston.gitops.task;

import com.google.gson.JsonElement;
import eu.aston.gitops.kube.Pod;
import eu.aston.gitops.service.KubeService;
import eu.aston.gitops.service.RepoService;
import eu.aston.gitops.utils.GsonPath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

public class RepoTask implements ITask {
    private final Logger LOGGER = LoggerFactory.getLogger(RepoTask.class);

    private final KubeService kubeService;
    private final RepoService repoService;
    private final String host;
    private final Set<String> opsNamespaces;

    public RepoTask(KubeService kubeService, RepoService repoService, String host, Set<String> opsNamespaces) {
        this.kubeService = kubeService;
        this.repoService = repoService;
        this.host = host;
        this.opsNamespaces = opsNamespaces;
    }

    public String getHost() {
        return host;
    }

    /**
     * Reloading most of a namespace at once is almost always a bug in the comparison rather than
     * a real rollout, so above this share of the namespace nothing is reloaded and the run says so.
     */
    private static final double MAX_RELOAD_RATIO = envRatio("MAX_RELOAD_RATIO", 0.5d);
    private static final int MIN_RELOAD_LIMIT = 3;

    @Override
    public void exec(Map<String, Object> data) {
        Map<String, Set<String>> imageDigestCache = new HashMap<>();
        for (String namespace : opsNamespaces) {
            LOGGER.info("scan namespace {}", namespace);
            List<Pod> pods = kubeService.listPods(namespace);
            List<Pod> reload = new ArrayList<>();
            for (Pod pod : pods) {
                if (checkPodImages(pod, imageDigestCache)) {
                    reload.add(pod);
                }
            }
            int limit = Math.max(MIN_RELOAD_LIMIT, (int) (pods.size() * MAX_RELOAD_RATIO));
            if (reload.size() > limit) {
                LOGGER.warn("refuse to reload {} of {} pods in {} (limit {}), looks like a bad image check: {}",
                        reload.size(), pods.size(), namespace, limit,
                        reload.stream().map(Pod::name).toList());
                continue;
            }
            for (Pod pod : reload) {
                LOGGER.info("reload pod {}/{}", pod.namespace(), pod.name());
                kubeService.deletePod(pod.namespace(), pod.name());
            }
        }
    }

    private static double envRatio(String name, double defaultValue) {
        try {
            String v = System.getenv(name);
            if (v == null || v.isBlank()) {
                return defaultValue;
            }
            double d = Double.parseDouble(v.trim());
            return d > 0 && d <= 1 ? d : defaultValue;
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private boolean checkPodImages(Pod pod, Map<String, Set<String>> imageDigestCache) {
        repoService.addStorageSecrets(pod.namespace(), podImagePullSecret(pod));
        List<ImageData> arr = getImageData(pod);
        for (ImageData image : arr) {
            if (image.image() != null && image.imageID() != null && image.image().startsWith(host)) {
                String aktHash = image.hash();
                if (aktHash != null) {
                    Set<String> repoDigests = imageDigestCache.computeIfAbsent(image.image(), repoService::imageDigests);
                    // an empty set means the registry could not be asked, which is not a reason to reload
                    if (!repoDigests.isEmpty() && !repoDigests.contains(aktHash)) {
                        LOGGER.debug("pod {}/{} hash {} not in {}", pod.namespace(), pod.name(), aktHash, repoDigests);
                        return true;
                    }
                } else {
                    LOGGER.debug("pod {}/{} null hash", pod.namespace(), pod.name());
                }
            }
        }
        return false;
    }

    private List<ImageData> getImageData(Pod pod) {
        return GsonPath.arrayMap(pod.raw(), this::podImage, "status", "containerStatuses", "*");
    }

    private List<String> podImagePullSecret(Pod pod) {
        return GsonPath.arrayMap(pod.raw(), GsonPath::asString, "spec", "imagePullSecrets", "*", "name");
    }

    private ImageData podImage(JsonElement e) {
        String image = GsonPath.str(e, "image");
        String imageID = GsonPath.str(e, "imageID");
        if (image != null && imageID != null) {
            String[] items = imageID.split("@");
            if (items.length > 1) {
                return new ImageData(image, imageID, items[items.length - 1]);
            }
        }
        return null;
    }

    public record ImageData(String image,
                            String imageID,
                            String hash) {
    }
}
