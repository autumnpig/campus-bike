package cn.campusbike.planner;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class PlannerModuleTest {
  @Test
  void plannerRequiresOnlyJavaBase() {
    ModuleDescriptor descriptor =
        ModuleFinder.of(Path.of(System.getProperty("planner.classes")))
            .find("cn.campusbike.planner")
            .orElseThrow()
            .descriptor();

    assertEquals(
        Set.of("java.base"),
        descriptor.requires().stream()
            .map(ModuleDescriptor.Requires::name)
            .collect(Collectors.toSet()));
  }
}
