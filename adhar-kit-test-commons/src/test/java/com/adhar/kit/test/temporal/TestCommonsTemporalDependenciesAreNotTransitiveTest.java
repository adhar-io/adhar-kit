package com.adhar.kit.test.temporal;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Design 0029 §10.2: test-commons offers Temporal test support WITHOUT handing every project that uses
 * test-commons the Temporal SDK and its test server. Every Temporal dependency of this module must be
 * {@code provided} and {@code optional}.
 */
class TestCommonsTemporalDependenciesAreNotTransitiveTest {

    @Test
    void everyTemporalDependencyIsProvidedAndOptional() throws Exception {
        var document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(Path.of("pom.xml").toFile());
        Element project = document.getDocumentElement();
        Element dependencies = (Element) project.getElementsByTagName("dependencies").item(0);
        NodeList nodes = dependencies.getElementsByTagName("dependency");
        List<String> temporal = new ArrayList<>();
        List<String> leaking = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element dependency = (Element) nodes.item(i);
            String group = text(dependency, "groupId");
            String artifact = text(dependency, "artifactId");
            if (!group.equals("io.temporal") && !artifact.contains("temporal")) {
                continue;
            }
            temporal.add(group + ":" + artifact);
            if (!"provided".equals(text(dependency, "scope")) || !"true".equals(text(dependency, "optional"))) {
                leaking.add(group + ":" + artifact);
            }
        }

        assertThat(temporal).contains("io.temporal:temporal-testing", "com.adhar.kit:adhar-kit-temporal");
        assertThat(leaking).as("Temporal dependencies a test-commons user would inherit").isEmpty();
    }

    private static String text(Element parent, String tag) {
        NodeList nodes = parent.getElementsByTagName(tag);
        return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent().strip();
    }
}
