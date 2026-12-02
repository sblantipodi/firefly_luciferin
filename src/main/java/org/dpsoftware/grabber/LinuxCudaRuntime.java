/*
  LinuxCudaRuntime.java

  Firefly Luciferin, very fast Java Screen Capture software designed
  for Glow Worm Luciferin firmware.

  Copyright © 2020 - 2026  Davide Perini  (https://github.com/sblantipodi)

  This program is free software: you can redistribute it and/or modify
  it under the terms of the GNU General Public License as published by
  the Free Software Foundation, either version 3 of the License, or
  (at your option) any later version.

  This program is distributed in the hope that it will be useful,
  but WITHOUT ANY WARRANTY; without even the implied warranty of
  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
  GNU General Public License for more details.

  You should have received a copy of the GNU General Public License
  along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/
package org.dpsoftware.grabber;

import com.sun.jna.NativeLibrary;
import lombok.extern.slf4j.Slf4j;
import org.dpsoftware.config.EnvConstants;

import java.io.File;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.lang.module.ModuleDescriptor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;

/** Locate optional Linux NVRTC libraries before GStreamer first loads nvcodec. */
@Slf4j
final class LinuxCudaRuntime {
    private static boolean checked;

    private LinuxCudaRuntime() {}

    /**
     * Makes an installed NVRTC runtime available to GStreamer before it loads nvcodec.
     * Runs once per process, preserves an explicit library override, and leaves CUDA optional
     * when no usable runtime is found.
     */
    static synchronized void configure() {
        if (checked || System.getenv(EnvConstants.GST_CUDA_NVRTC_LIBNAME) != null) {
            return;
        }
        checked = true;
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup.libraryLookup("libnvrtc.so", arena);
            return;
        } catch (IllegalArgumentException | IllegalCallerException ignored) {
            // Fall back to JNA for versioned libraries or JVMs restricting direct native access.
        }
        try {
            addToolkitSearchPaths();
            NativeLibrary nvrtc = NativeLibrary.getInstance("nvrtc");
            Path library = nvrtc.getFile().toPath();
            if (!library.isAbsolute()) {
                return;
            }
            // NVRTC dlopens its matching builtins by SONAME. Loading it here also works for
            // toolkit directories outside the dynamic loader's startup search path.
            int[] major = new int[1];
            int[] minor = new int[1];
            if (nvrtc.getFunction("nvrtcVersion").invokeInt(new Object[]{major, minor}) == 0) {
                Path builtins = library.resolveSibling("libnvrtc-builtins.so." + major[0] + "." + minor[0]);
                if (Files.isRegularFile(builtins)) {
                    System.load(builtins.toString());
                }
            }
            if (ImageProcessor.LinuxLibC.INSTANCE.setenv(EnvConstants.GST_CUDA_NVRTC_LIBNAME, library.toString(), 0) == 0) {
                log.debug("Using CUDA runtime compiler {}", library);
            }
        } catch (LinkageError | RuntimeException e) {
            log.debug("Optional CUDA runtime compiler unavailable", e);
        }
    }

    /**
     * Adds the default CUDA toolkit directory and versioned installations under {@code /usr/local}
     * to JNA's NVRTC search path. Versioned directories are searched from newest to oldest.
     */
    private static void addToolkitSearchPaths() {
        NativeLibrary.addSearchPath("nvrtc", "/usr/local/cuda/lib64");
        File[] toolkits = new File("/usr/local").listFiles(file -> file.getName().matches("cuda-[1-9][0-9]*(\\.[0-9]+)*"));
        if (toolkits != null) {
            Arrays.sort(toolkits, Comparator.comparing((File dir) -> ModuleDescriptor.Version.parse(
                    dir.getName().substring("cuda-".length()))).reversed());
            for (File toolkit : toolkits) {
                NativeLibrary.addSearchPath("nvrtc", new File(toolkit, "lib64").getPath());
            }
        }
    }
}
