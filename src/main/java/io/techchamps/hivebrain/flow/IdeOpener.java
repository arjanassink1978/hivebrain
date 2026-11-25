package io.techchamps.hivebrain.flow;

import io.techchamps.hivebrain.project.LocalRepositoryProperties;
import io.techchamps.hivebrain.run.RunService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Opent een map of bestand in de IDE van de gebruiker, vanuit de visualisatie. Alleen paden binnen een map waarin een
 * agent werkte of een geconfigureerde repository; het commando komt uit de configuratie, nooit uit het verzoek.
 */
@Component
public class IdeOpener {

    private final RunService runs;
    private final LocalRepositoryProperties localPaths;
    private final String command;

    public IdeOpener(RunService runs, LocalRepositoryProperties localPaths,
                     @Value("${hivebrain.flow.open-command:code}") String command) {
        this.runs = runs;
        this.localPaths = localPaths;
        this.command = command;
    }

    /** @return het commando dat is gebruikt */
    public String open(String requested) {
        Path path = real(Path.of(requested));
        if (!Files.exists(path) || !allowedRoots().stream().anyMatch(path::startsWith)) {
            throw new IllegalArgumentException("Dit pad hoort niet bij een repository waarin Hivebrain werkte: " + requested);
        }
        for (String cmd : List.of(command, "open")) {
            try {
                new ProcessBuilder(cmd, path.toString()).redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                return cmd;
            } catch (IOException e) {
                // volgende poging: 'open' is het standaardprogramma van macOS
            }
        }
        throw new IllegalStateException("Kon de IDE niet starten met '" + command + "'; stel hivebrain.flow.open-command in");
    }

    List<Path> allowedRoots() {
        List<Path> roots = new ArrayList<>();
        for (String dir : runs.workDirs()) {
            roots.add(real(Path.of(dir)));
        }
        localPaths.repositories().values().forEach(dir -> roots.add(real(Path.of(dir))));
        return roots;
    }

    private static Path real(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException e) {
            return p.toAbsolutePath().normalize();
        }
    }
}
