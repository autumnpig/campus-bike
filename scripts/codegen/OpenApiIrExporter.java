import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Offline OpenAPI YAML -> canonical JSON IR exporter.
 * Reuses cached jackson-dataformat-yaml + jackson-databind + snakeyaml from ~/.m2/repository.
 * Zero network access, zero extra dependencies.
 */
public class OpenApiIrExporter {
  public static void main(String[] args) throws Exception {
    if (args.length < 2) {
      System.err.println("Usage: OpenApiIrExporter <openapi.yaml> <output-ir.json>");
      System.exit(1);
    }
    File inputFile = new File(args[0]);
    Path outputPath = Path.of(args[1]);
    if (!inputFile.isFile()) {
      System.err.println("OpenAPI file not found: " + inputFile.getAbsolutePath());
      System.exit(1);
    }

    ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
    JsonNode root = yamlMapper.readTree(inputFile);

    ObjectMapper jsonMapper = new ObjectMapper();
    jsonMapper.enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    jsonMapper.enable(SerializationFeature.INDENT_OUTPUT);

    if (outputPath.getParent() != null) {
      Files.createDirectories(outputPath.getParent());
    }
    jsonMapper.writeValue(outputPath.toFile(), root);
  }
}
