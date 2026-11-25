package io.techchamps.hivebrain.build;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.nio.file.Path;

/**
 * Schrijft een kopie van de pom met PIT (inclusief JUnit 5-plugin) erin, zodat de pom van de repository zelf niet
 * hoeft te veranderen. De kopie staat naast het origineel zodat relatieve paden kloppen.
 */
public final class PomInjector {

    public static final String PIT_VERSION = "1.19.6";
    public static final String PIT_JUNIT5_VERSION = "1.2.2";
    public static final String JACOCO_VERSION = "0.8.13";
    public static final String INJECTED_POM = ".hivebrain-pom.xml";

    private PomInjector() {
    }

    public static Path inject(Path projectDir) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            Document doc = factory.newDocumentBuilder().parse(projectDir.resolve("pom.xml").toFile());
            Element project = doc.getDocumentElement();
            Element plugins = child(doc, child(doc, project, "build"), "plugins");

            Element pit = plugin(doc, "org.pitest", "pitest-maven", PIT_VERSION);
            Element deps = child(doc, pit, "dependencies");
            Element dep = doc.createElementNS(project.getNamespaceURI(), "dependency");
            add(doc, dep, "groupId", "org.pitest");
            add(doc, dep, "artifactId", "pitest-junit5-plugin");
            add(doc, dep, "version", PIT_JUNIT5_VERSION);
            deps.appendChild(dep);
            Element config = child(doc, pit, "configuration");
            Element formats = child(doc, config, "outputFormats");
            add(doc, formats, "outputFormat", "XML");
            add(doc, config, "timestampedReports", "false");
            plugins.appendChild(pit);

            Path out = projectDir.resolve(INJECTED_POM);
            TransformerFactory.newInstance().newTransformer()
                    .transform(new DOMSource(doc), new StreamResult(out.toFile()));
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("Kon pom niet aanpassen voor PIT: " + e.getMessage(), e);
        }
    }

    private static Element plugin(Document doc, String group, String artifact, String version) {
        Element plugin = doc.createElementNS(doc.getDocumentElement().getNamespaceURI(), "plugin");
        add(doc, plugin, "groupId", group);
        add(doc, plugin, "artifactId", artifact);
        add(doc, plugin, "version", version);
        return plugin;
    }

    /** Het eerste kind met deze naam, of een nieuw kind als het er niet is. */
    private static Element child(Document doc, Element parent, String name) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && name.equals(e.getLocalName())) {
                return e;
            }
        }
        Element created = doc.createElementNS(doc.getDocumentElement().getNamespaceURI(), name);
        parent.appendChild(created);
        return created;
    }

    private static void add(Document doc, Element parent, String name, String text) {
        Element e = doc.createElementNS(doc.getDocumentElement().getNamespaceURI(), name);
        e.setTextContent(text);
        parent.appendChild(e);
    }
}
