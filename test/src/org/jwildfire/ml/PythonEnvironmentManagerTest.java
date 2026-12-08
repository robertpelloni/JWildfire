package org.jwildfire.ml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PythonEnvironmentManager against a fake CommandRunner — headless, no real
 * Python. The fake simulates `python -m venv` by creating the interpreter
 * file, so the manager's post-creation verification stays meaningful.
 */
public class PythonEnvironmentManagerTest {

  private static final class FakeCommandRunner implements CommandRunner {
    final List<List<String>> invocations = new ArrayList<>();
    int failOnInvocation = -1; // 1-based; -1 = never fail
    boolean createInterpreterOnVenv = true;

    @Override
    public CommandResult run(List<String> command, Path workDir, Duration timeout) {
      invocations.add(List.copyOf(command));
      if (command.size() >= 3 && "venv".equals(command.get(2)) && createInterpreterOnVenv) {
        try {
          Path root = Path.of(command.get(3));
          Path interpreter = PythonEnvironmentManager.interpreterFor(root);
          Files.createDirectories(interpreter.getParent());
          Files.writeString(interpreter, "fake");
        }
        catch (IOException e) {
          throw new RuntimeException(e);
        }
      }
      if (invocations.size() == failOnInvocation) {
        return new CommandResult(1, "", "simulated failure");
      }
      return new CommandResult(0, "", "");
    }
  }

  @Test
  public void testEnsureCreatesVenvAndInstallsRequirements(@TempDir Path baseDir) throws Exception {
    FakeCommandRunner fake = new FakeCommandRunner();
    PythonEnvironmentManager mgr = new PythonEnvironmentManager(baseDir, "python", fake, Duration.ofSeconds(30));

    EnvHandle handle = mgr.ensure(EnvSpec.of("voc_base", "numpy", "scipy"));

    assertEquals("voc_base", handle.name());
    assertEquals(baseDir.resolve("voc_base").toAbsolutePath().normalize(), handle.root());
    assertEquals(PythonEnvironmentManager.interpreterFor(handle.root()), handle.interpreter());
    assertTrue(Files.isRegularFile(handle.interpreter()), "fake venv must leave the interpreter behind");

    assertEquals(2, fake.invocations.size());
    List<String> create = fake.invocations.get(0);
    assertTrue(create.contains("venv") && create.contains(handle.root().toString()), "create argv: " + create);
    List<String> pip = fake.invocations.get(1);
    assertTrue(pip.contains("-m") && pip.contains("pip") && pip.contains("install"), "pip argv: " + pip);
    assertTrue(pip.contains("numpy") && pip.contains("scipy"), "pip argv: " + pip);
  }

  @Test
  public void testEnsureIsIdempotent(@TempDir Path baseDir) throws Exception {
    FakeCommandRunner fake = new FakeCommandRunner();
    PythonEnvironmentManager mgr = new PythonEnvironmentManager(baseDir, "python", fake, Duration.ofSeconds(30));

    mgr.ensure(EnvSpec.of("voc_base", "numpy"));
    mgr.ensure(EnvSpec.of("voc_base", "numpy"));

    assertEquals(2, fake.invocations.size(), "second ensure must not create or reinstall");
  }

  @Test
  public void testChangedRequirementsTriggerReinstall(@TempDir Path baseDir) throws Exception {
    FakeCommandRunner fake = new FakeCommandRunner();
    PythonEnvironmentManager mgr = new PythonEnvironmentManager(baseDir, "python", fake, Duration.ofSeconds(30));

    mgr.ensure(EnvSpec.of("voc_sd", "torch"));
    mgr.ensure(EnvSpec.of("voc_sd", "torch", "diffusers"));

    assertEquals(3, fake.invocations.size(), "create + two installs (requirements changed)");
  }

  @Test
  public void testVenvCreationFailureSurfaces(@TempDir Path baseDir) {
    FakeCommandRunner fake = new FakeCommandRunner();
    fake.failOnInvocation = 1;
    PythonEnvironmentManager mgr = new PythonEnvironmentManager(baseDir, "python", fake, Duration.ofSeconds(30));

    MlException e = assertThrows(MlException.class, () -> mgr.ensure(EnvSpec.of("voc_base", "numpy")));
    assertTrue(e.getMessage().contains("venv creation failed"));
  }

  @Test
  public void testPipFailureSurfaces(@TempDir Path baseDir) {
    FakeCommandRunner fake = new FakeCommandRunner();
    fake.failOnInvocation = 2;
    PythonEnvironmentManager mgr = new PythonEnvironmentManager(baseDir, "python", fake, Duration.ofSeconds(30));

    MlException e = assertThrows(MlException.class, () -> mgr.ensure(EnvSpec.of("voc_base", "numpy")));
    assertTrue(e.getMessage().contains("pip install failed"));
  }

  @Test
  public void testPhantomVenvCreationRejected(@TempDir Path baseDir) {
    FakeCommandRunner fake = new FakeCommandRunner();
    fake.createInterpreterOnVenv = false; // "python -m venv" succeeds but nothing appears
    PythonEnvironmentManager mgr = new PythonEnvironmentManager(baseDir, "python", fake, Duration.ofSeconds(30));

    MlException e = assertThrows(MlException.class, () -> mgr.ensure(EnvSpec.of("voc_base")));
    assertTrue(e.getMessage().contains("interpreter missing"));
  }

  @Test
  public void testRequirementsFileFlow(@TempDir Path baseDir) throws Exception {
    Path reqs = baseDir.resolve("reqs.txt");
    Files.writeString(reqs, "numpy==2.0.0\n");
    FakeCommandRunner fake = new FakeCommandRunner();
    PythonEnvironmentManager mgr = new PythonEnvironmentManager(baseDir, "python", fake, Duration.ofSeconds(30));

    mgr.ensure(new EnvSpec("voc_base", List.of(), reqs));

    List<String> pip = fake.invocations.get(1);
    assertTrue(pip.contains("-r") && pip.contains(reqs.toAbsolutePath().normalize().toString()), "pip argv: " + pip);
  }

  @Test
  public void testSpecValidation() {
    assertThrows(IllegalArgumentException.class, () -> EnvSpec.of("bad name!", "numpy"));
    assertThrows(IllegalArgumentException.class, () -> EnvSpec.of("voc", " "));
  }
}
