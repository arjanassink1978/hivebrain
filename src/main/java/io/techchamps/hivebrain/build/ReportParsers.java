package io.techchamps.hivebrain.build;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Leest de XML-rapporten van PIT en JaCoCo. */
public final class ReportParsers {

    private static final Set<String> DETECTED = Set.of("KILLED", "TIMED_OUT", "MEMORY_ERROR", "RUN_ERROR");

    private ReportParsers() {
    }

    public static MutationReport parsePit(Path mutationsXml) {
        Document doc = parse(mutationsXml);
        NodeList nodes = doc.getElementsByTagName("mutation");
        int total = 0;
        int detected = 0;
        List<MutationReport.Survivor> survivors = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element m = (Element) nodes.item(i);
            String status = m.getAttribute("status");
            if (status.equals("NON_VIABLE")) {
                continue;
            }
            total++;
            if (DETECTED.contains(status)) {
                detected++;
            } else if (status.equals("SURVIVED") || status.equals("NO_COVERAGE")) {
                survivors.add(new MutationReport.Survivor(text(m, "mutatedClass"), text(m, "mutatedMethod"),
                        Integer.parseInt(text(m, "lineNumber")), text(m, "mutator"), text(m, "description"),
                        status.equals("NO_COVERAGE")));
            }
        }
        return new MutationReport(total, detected, survivors);
    }

    /** Line coverage in procenten uit jacoco.xml (de counter van het hele rapport staat als laatste op het toplevel). */
    public static double parseJacocoLineCoverage(Path jacocoXml) {
        Document doc = parse(jacocoXml);
        Element report = doc.getDocumentElement();
        for (var node = report.getLastChild(); node != null; node = node.getPreviousSibling()) {
            if (node instanceof Element e && e.getTagName().equals("counter") && e.getAttribute("type").equals("LINE")) {
                double missed = Double.parseDouble(e.getAttribute("missed"));
                double covered = Double.parseDouble(e.getAttribute("covered"));
                return missed + covered == 0 ? 100.0 : 100.0 * covered / (missed + covered);
            }
        }
        return 0.0;
    }

    private static String text(Element parent, String tag) {
        return parent.getElementsByTagName(tag).item(0).getTextContent();
    }

    private static Document parse(Path file) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            // JaCoCo's rapport verwijst naar een DTD; die halen we niet op.
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
            return factory.newDocumentBuilder().parse(file.toFile());
        } catch (Exception e) {
            throw new IllegalStateException("Kon rapport niet lezen: " + file + ": " + e.getMessage(), e);
        }
    }
}
