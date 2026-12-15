package eu.aston.gitops.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import eu.aston.gitops.kube.ConfigMap;
import eu.aston.gitops.kube.Pod;
import eu.aston.gitops.kube.Secret;
import eu.aston.gitops.utils.ExecProcess;
import eu.aston.gitops.utils.GsonPath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

public class KubeService {

    private final static Logger LOGGER = LoggerFactory.getLogger(KubeService.class);

    public List<String> listNamespaces() {
        return kubeGetList(List.of("kubectl", "get", "ns", "-ojson"), this::parseNsName);
    }

    private String parseNsName(JsonElement el) {
        return GsonPath.str(el, "metadata", "name");
    }

    public void kustomizeApply(File nsDir) {
        kubeCall(List.of("kubectl", "apply", "-k", nsDir.getAbsolutePath()));
    }

    public List<Pod> listPods(String namespace) {
        return kubeGetList(List.of("kubectl", "get", "pod", "-n", namespace, "-ojson"), this::parsePod);
    }

    private Pod parsePod(JsonElement el) {
        String name = GsonPath.str(el, "metadata", "name");
        String namespace = GsonPath.str(el, "metadata", "namespace");
        return new Pod(name, namespace, el);
    }

    public ConfigMap getConfigMap(String namespace, String name) {
        return kubeGet1(List.of("kubectl", "get", "configmap", "-n", namespace, name, "-ojson"), this::parseConfigMap);
    }

    public List<ConfigMap> listConfigMapsByLabel(String query) {
        return kubeGetList(List.of("kubectl", "get", "configmap", "-A", "-l", query, "-ojson"), this::parseConfigMap);
    }

    private ConfigMap parseConfigMap(JsonElement el) {
        String name = GsonPath.str(el, "metadata", "name");
        String namespace = GsonPath.str(el, "metadata", "namespace");
        return new ConfigMap(name, namespace, el);
    }

    public Secret getSecret(String namespace, String name) {
        return kubeGet1(List.of("kubectl", "get", "secret", "-n", namespace, name, "-ojson"), this::parseSecret);
    }

    private Secret parseSecret(JsonElement el) {
        String name = GsonPath.str(el, "metadata", "name");
        String namespace = GsonPath.str(el, "metadata", "namespace");
        return new Secret(name, namespace, el);
    }

    private static final List<String> rolloutTypes = List.of("Deployment", "StatefulSet", "DaemonSet");

    public void reloadPods(List<Pod> pods) {
        List<String> owners = new ArrayList<>();
        for (Pod pod : pods) {
            JsonElement owner = GsonPath.el(pod.raw(), "metadata", "ownerReferences", "0");
            String ownerKind = GsonPath.str(owner, "kind");
            String ownerName = GsonPath.str(owner, "name");
            if ("ReplicaSet".equals(ownerKind) && ownerName != null) {
                //kubectl rollout restart nepodporuje ReplicaSet, hladame jej Deployment
                JsonElement rsOwner = getReplicaSetOwner(pod.namespace(), ownerName);
                ownerKind = GsonPath.str(rsOwner, "kind");
                ownerName = GsonPath.str(rsOwner, "name");
            }
            if (ownerKind != null && ownerName != null && rolloutTypes.contains(ownerKind)) {
                String key = pod.namespace() + "/" + ownerKind + ":" + ownerName;
                if (owners.contains(key)) continue;
                owners.add(key);
                kubeCall(List.of("kubectl", "rollout", "restart", ownerKind, "-n", pod.namespace(), ownerName));
                continue;
            }
            kubeCall(List.of("kubectl", "delete", "pod", "-n", pod.namespace(), pod.name()));
        }
    }

    private JsonElement getReplicaSetOwner(String namespace, String name) {
        JsonElement rs = kubeGet1(List.of("kubectl", "get", "replicaset", "-n", namespace, name, "-ojson"),
                                  Function.identity());
        return GsonPath.el(rs, "metadata", "ownerReferences", "0");
    }

    public void deletePod(String namespace, String name) {
        kubeCall(List.of("kubectl", "delete", "pod", "-n", namespace, name));
    }

    public void watch(String resource, Consumer<String> changesConsumer, String query) {
        ExecProcess.execStream(new File("."),
                List.of("kubectl", "get", resource,
                        "-A", "--watch", "--watch-only", "--no-headers",
                        "-l", query),
                changesConsumer);
    }

    protected void kubeCall(List<String> cmd) {
        try {
            ExecProcess.execStream(new File("."), cmd, System.out::println);
        } catch (Exception ignore) {
        }
    }

    private <T> List<T> kubeGetList(List<String> cmd, Function<JsonElement, T> convert) {
        try {
            StringBuilder out = new StringBuilder();
            ExecProcess.execBuilder(new File("."), cmd, out);
            JsonElement root = parseKubeJson(out.toString());
            JsonElement items = root.isJsonObject() ? root.getAsJsonObject().get("items") : null;
            if (items == null || !items.isJsonArray()) {
                throw new IllegalStateException("missing items in kubectl json response");
            }
            JsonArray arr = items.getAsJsonArray();
            return arr.asList().stream()
                    .map(convert)
                    .toList();
        } catch (Exception e) {
            LOGGER.warn("exec kubectl {}", e.getMessage());
            LOGGER.debug("exec kubectl trace", e);
            return List.of();
        }
    }

    private <T> T kubeGet1(List<String> cmd, Function<JsonElement, T> convert) {
        try {
            StringBuilder out = new StringBuilder();
            ExecProcess.execBuilder(new File("."), cmd, out);
            JsonElement root = parseKubeJson(out.toString());
            return convert.apply(root);
        } catch (Exception e) {
            LOGGER.warn("exec kubectl {}", e.getMessage());
            LOGGER.debug("exec kubectl trace", e);
            return null;
        }
    }

    /**
     * kubectl can mix warnings (deprecation notices, auth plugin messages, ...) into its stdout,
     * before or after the json document. Parse only the json part instead of failing on the whole output.
     */
    static JsonElement parseKubeJson(String out) {
        int start = jsonStart(out);
        if (start < 0) {
            throw new IllegalStateException("no json in kubectl output: " + shorten(out));
        }
        if (start > 0) {
            LOGGER.warn("ignore kubectl output before json: {}", shorten(out.substring(0, start)));
        }
        try (JsonReader reader = new JsonReader(new StringReader(out.substring(start)))) {
            // parseReader(JsonReader) reads a single value and ignores anything trailing it
            return JsonParser.parseReader(reader);
        } catch (Exception e) {
            throw new IllegalStateException("invalid kubectl json: " + e.getMessage(), e);
        }
    }

    private static int jsonStart(String out) {
        int pos = 0;
        while (pos < out.length()) {
            int eol = out.indexOf('\n', pos);
            int end = eol < 0 ? out.length() : eol;
            int from = pos;
            while (from < end && Character.isWhitespace(out.charAt(from))) from++;
            if (from < end && (out.charAt(from) == '{' || out.charAt(from) == '[')) {
                return from;
            }
            if (eol < 0) break;
            pos = eol + 1;
        }
        return -1;
    }

    private static String shorten(String s) {
        String t = s.strip().replace('\n', ' ');
        return t.length() > 200 ? t.substring(0, 200) + "..." : t;
    }
}
