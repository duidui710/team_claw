package vip.mate.config;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class PolarDbxKubernetesManifestTest {

    @Test
    void allKubernetesManifestsAreValidYamlDocuments() throws IOException {
        Path manifestDir = Path.of("..", "deploy", "k8s").normalize();
        assertThat(manifestDir).isDirectory();

        List<Path> manifests;
        try (Stream<Path> paths = Files.list(manifestDir)) {
            manifests = paths
                    .filter(path -> path.getFileName().toString().endsWith(".yaml"))
                    .sorted()
                    .toList();
        }
        assertThat(manifests).hasSizeGreaterThanOrEqualTo(9);

        Yaml yaml = new Yaml();
        for (Path manifest : manifests) {
            try (Reader reader = Files.newBufferedReader(manifest)) {
                Object document = yaml.load(reader);
                assertThat(document)
                        .as("top-level YAML document in %s", manifest)
                        .isInstanceOf(Map.class);
                @SuppressWarnings("unchecked")
                Map<String, Object> root = (Map<String, Object>) document;
                assertThat(root).as("apiVersion in %s", manifest).containsKey("apiVersion");
                assertThat(root).as("kind in %s", manifest).containsKey("kind");
            }
        }
    }
}
