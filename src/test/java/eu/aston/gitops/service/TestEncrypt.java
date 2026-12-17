package eu.aston.gitops.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class TestEncrypt {

    /**
     * A decrypted value is dropped into the file as-is: backslashes and dollars in it are data,
     * not replacement syntax. A JSON private key carries \n, which used to be eaten.
     */
    @Test
    public void testDecryptKeepsBackslashAndDollar() throws Exception {
        EncryptService encryptService = new EncryptService();
        String key = "cGFzc3dvcmQxMjM=";
        String secret = "{\\n\"private_key\":\"-----BEGIN\\nAB$CD\\n-----END\"}";

        Path src = Files.createTempDirectory("enc-src");
        Path des = Files.createTempDirectory("enc-des");
        Files.writeString(src.resolve("app.properties"),
                "firebase.serviceAccount=enc(" + encryptService.encrypt(secret, key) + ")\n",
                StandardCharsets.UTF_8);

        encryptService.decryptDir(src.toFile(), des.toFile(), key);

        String out = Files.readString(new File(des.toFile(), "app.properties").toPath(), StandardCharsets.UTF_8);
        Assertions.assertEquals("firebase.serviceAccount=" + secret + "\n", out);
    }
}
