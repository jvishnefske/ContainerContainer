package org.artifactory.util;

import org.jdom2.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.InputSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** XmlUtils' lenient parser accepts a DOCTYPE but never reads the external DTD or entities it names. */
class XmlUtilsExternalEntityTest {

    @Test
    void anExternalEntityIsNotRead(@TempDir Path dir) throws IOException {
        Path secret = dir.resolve("secret.txt");
        Files.writeString(secret, "top-secret", StandardCharsets.UTF_8);
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]>"
                + "<r>before&x;after</r>";

        Document document = XmlUtils.parse(xml);

        assertThat(document.getRootElement().getValue()).doesNotContain("top-secret").contains("before");
    }

    @Test
    void anExternalDtdIsNotFetched() {
        // Nothing listens on port 1: fetching the DTD would fail the parse
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE r SYSTEM \"http://127.0.0.1:1/r.dtd\"><r>ok</r>";

        assertThat(XmlUtils.parse(xml).getRootElement().getText()).isEqualTo("ok");
    }

    @Test
    void theEntityResolverAnswersEmptyContent() throws Exception {
        InputSource source = XmlUtils.createSaxBuilder().getEntityResolver()
                .resolveEntity(null, "file:///etc/passwd");

        assertThat(source.getCharacterStream().read()).isEqualTo(-1);
    }
}
