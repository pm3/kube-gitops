package eu.aston.gitops.service;

import com.google.gson.JsonElement;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class TestKubeJson {

    private static final String JSON = """
            {
                "kind": "List",
                "items": [
                    {"metadata": {"name": "n1"}}
                ]
            }
            """;

    @Test
    public void testPlainJson() {
        JsonElement el = KubeService.parseKubeJson(JSON);
        Assertions.assertEquals(1, el.getAsJsonObject().getAsJsonArray("items").size());
    }

    @Test
    public void testWarningBeforeJson() {
        String out = "Warning: v1 ComponentStatus is deprecated in v1.19+\n" + JSON;
        JsonElement el = KubeService.parseKubeJson(out);
        Assertions.assertEquals("List", el.getAsJsonObject().get("kind").getAsString());
    }

    @Test
    public void testWarningAfterJson() {
        String out = JSON + "W1206 10:00:00.000 1 warnings.go:70] some client-go warning\n";
        JsonElement el = KubeService.parseKubeJson(out);
        Assertions.assertEquals("List", el.getAsJsonObject().get("kind").getAsString());
    }

    @Test
    public void testWarningAroundJson() {
        String out = "Warning: something deprecated\n" + JSON + "Warning: trailing note\n";
        JsonElement el = KubeService.parseKubeJson(out);
        Assertions.assertEquals(1, el.getAsJsonObject().getAsJsonArray("items").size());
    }

    @Test
    public void testOnlyWarnings() {
        Assertions.assertThrows(IllegalStateException.class,
                () -> KubeService.parseKubeJson("Warning: no cluster reachable\n"));
    }

    @Test
    public void testEmptyOutput() {
        Assertions.assertThrows(IllegalStateException.class, () -> KubeService.parseKubeJson(""));
    }
}
