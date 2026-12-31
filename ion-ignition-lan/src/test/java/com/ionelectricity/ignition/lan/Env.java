package com.ionelectricity.ignition.lan;

import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;

/**
 * Where the tests find ion-lan-simulator: the environment variable ION_LAN_SIMULATOR names a
 * checkout of it whose fixtures name channels and relay groups by id (ion-lan#7). Without it, the tests that need it
 * are skipped, unless IONLAN_NEED_SIMULATOR is set, as in the other ion-lan repositories: then they
 * fail. PYTHON names the interpreter that runs the simulator (python3 by default).
 */
final class Env {
    private Env() {}

    static final String PYTHON = System.getenv().getOrDefault("PYTHON", "python3");

    /** The ion-lan-simulator checkout, or the test is skipped (or fails, with IONLAN_NEED_SIMULATOR). */
    static Path simulator() {
        String root = System.getenv("ION_LAN_SIMULATOR");
        String problem = null;
        if (root == null || root.isBlank()) {
            problem = "ION_LAN_SIMULATOR isn't set";
        } else if (!Files.isRegularFile(Path.of(root, "simulator", "ion_sim.py"))
                || !Files.isDirectory(Path.of(root, "fixtures"))) {
            problem = "ION_LAN_SIMULATOR=" + root + " has no simulator/ion_sim.py and fixtures/";
        }
        if (problem != null) {
            String message = problem + ": set it to a checkout of ionelectricity/ion-lan-simulator, with its "
                    + "fixtures that name channels and groups by id, to run the fixture and simulator tests.";
            if (System.getenv("IONLAN_NEED_SIMULATOR") != null) {
                fail("IONLAN_NEED_SIMULATOR is set, but " + message);
            }
            Assumptions.abort(message);
        }
        return Path.of(root);
    }

    static Path fixtures() {
        return simulator().resolve("fixtures");
    }
}
