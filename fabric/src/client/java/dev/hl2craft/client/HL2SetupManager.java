package dev.hl2craft.client;

import dev.hl2craft.HL2Craft;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;

public final class HL2SetupManager {
	private static final Path CONFIG_PATH = Path.of("hl2craft_path.txt");
	private static Path cachedHL2Dir = null;

	public static Path findHL2Dir() {
		if (cachedHL2Dir != null) {
			if (Files.isRegularFile(cachedHL2Dir.resolve("hl2.exe"))) return cachedHL2Dir;
			cachedHL2Dir = null;
		}

		// A launcher override belongs to this session only.
		String override = System.getProperty("hl2.path");
		if (override != null && !override.isBlank()) {
			try {
				cachedHL2Dir = gameDirectory(override);
			} catch (InvalidPathException ignored) {}
			return cachedHL2Dir;
		}

		try {
			if (Files.isRegularFile(CONFIG_PATH)) {
				cachedHL2Dir = gameDirectory(Files.readString(CONFIG_PATH));
				if (cachedHL2Dir != null) return cachedHL2Dir;
			}
		} catch (Exception ignored) {}

		// 3. Scan Steam libraries
		List<Path> steamRoots = new ArrayList<>();

		// Query Windows registry for SteamPath
		try {
			Process proc = new ProcessBuilder("reg", "query", "HKCU\\Software\\Valve\\Steam", "/v", "SteamPath").start();
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
				String line;
				while ((line = reader.readLine()) != null) {
					if (line.contains("SteamPath") && line.contains("REG_SZ")) {
						String val = line.substring(line.indexOf("REG_SZ") + 6).trim();
						Path p = Path.of(val);
						if (Files.isDirectory(p)) steamRoots.add(p);
					}
				}
			}
		} catch (Exception ignored) {}

		// Standard drive locations
		for (char d = 'C'; d <= 'Z'; d++) {
			String drive = d + ":";
			steamRoots.add(Path.of(drive, "Program Files (x86)", "Steam"));
			steamRoots.add(Path.of(drive, "Program Files", "Steam"));
			steamRoots.add(Path.of(drive, "Steam"));
			steamRoots.add(Path.of(drive, "SteamLibrary"));
			steamRoots.add(Path.of(drive, "games", "Steam"));
			steamRoots.add(Path.of(drive, "Games", "Steam"));
		}

		Pattern vdfPathPattern = Pattern.compile("\"path\"\\s+\"([^\"]+)\"");
		for (Path root : steamRoots) {
			if (!Files.isDirectory(root)) continue;

			// Direct check
			Path directHl2 = root.resolve("steamapps/common/Half-Life 2");
			if (Files.isRegularFile(directHl2.resolve("hl2.exe"))) {
				setHL2Dir(directHl2);
				return directHl2;
			}

			// libraryfolders.vdf
			Path vdf = root.resolve("steamapps/libraryfolders.vdf");
			if (Files.exists(vdf)) {
				try {
					List<String> lines = Files.readAllLines(vdf);
					for (String line : lines) {
						Matcher m = vdfPathPattern.matcher(line);
						if (m.find()) {
							String libPathStr = m.group(1).replace("\\\\", "\\");
							Path libHl2 = Path.of(libPathStr, "steamapps", "common", "Half-Life 2");
							if (Files.isRegularFile(libHl2.resolve("hl2.exe"))) {
								setHL2Dir(libHl2);
								return libHl2;
							}
						}
					}
				} catch (Exception ignored) {}
			}
		}

		return null;
	}

	private static Path gameDirectory(String value) {
		if (value.isBlank()) return null;
		Path path = Path.of(value.strip()).toAbsolutePath().normalize();
		if (Files.isRegularFile(path) && path.getFileName().toString().equalsIgnoreCase("hl2.exe")) {
			return path.getParent();
		}
		return Files.isRegularFile(path.resolve("hl2.exe")) ? path : null;
	}

	public static void setHL2Dir(Path dir) {
		cachedHL2Dir = dir;
		try {
			Files.writeString(CONFIG_PATH, dir.toAbsolutePath().toString(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
		} catch (Exception ignored) {}
	}

	public static boolean isReShadeInstalled(Path hl2Dir) {
		if (hl2Dir == null) return false;
		return Files.isRegularFile(hl2Dir.resolve("bin/d3d9.dll")) || Files.isRegularFile(hl2Dir.resolve("d3d9.dll"));
	}

	public static byte[] getEmbeddedAddonBytes() {
		try (InputStream in = HL2SetupManager.class.getResourceAsStream("/assets/hl2craft/HL2Minecraft.addon32")) {
			if (in != null) return in.readAllBytes();
		} catch (Exception ignored) {}
		return null;
	}

	public static byte[] getEmbeddedShaderBytes() {
		try (InputStream in = HL2SetupManager.class.getResourceAsStream("/assets/hl2craft/HL2Minecraft.fx")) {
			if (in != null) return in.readAllBytes();
		} catch (Exception ignored) {}
		return null;
	}

	private static void installFile(Path target, byte[] bytes) throws java.io.IOException {
		if (Files.isRegularFile(target) && Files.size(target) == bytes.length
				&& Arrays.equals(Files.readAllBytes(target), bytes)) return;
		Files.createDirectories(target.getParent());
		Files.write(target, bytes);
	}

	public static boolean installOrUpdateAddon(Path hl2Dir) {
		if (hl2Dir == null) return false;
		byte[] addon = getEmbeddedAddonBytes();
		if (addon == null) return false;

		try {
			byte[] shader = getEmbeddedShaderBytes();
			if (shader == null) return false;
			for (Path dir : List.of(hl2Dir, hl2Dir.resolve("bin"))) {
				if (Files.isRegularFile(dir.resolve("d3d9.dll"))) {
					installFile(dir.resolve("HL2Minecraft.addon32"), addon);
					installFile(dir.resolve("reshade-shaders/Shaders/HL2Minecraft.fx"), shader);
				}
			}

			// Ensure ReShade.ini does not disable addon
			Path iniPath = hl2Dir.resolve("bin/ReShade.ini");
			if (!Files.exists(iniPath)) iniPath = hl2Dir.resolve("ReShade.ini");
			if (Files.exists(iniPath)) {
				String iniContent = Files.readString(iniPath);
				if (iniContent.contains("DisabledAddons=HL2Minecraft")) {
					iniContent = iniContent.replace("DisabledAddons=HL2Minecraft", "DisabledAddons=");
					Files.writeString(iniPath, iniContent);
				}
			}

			// Ensure custom autoexec.cfg exists
			try {
				Path cfgDir = hl2Dir.resolve("hl2/custom/hl2_minecraft/cfg");
				Files.createDirectories(cfgDir);
				Path autoexec = cfgDir.resolve("autoexec.cfg");
				if (!Files.exists(autoexec)) {
					String autoexecContent = "sv_cheats 1\ncon_enable 1\nr_drawviewmodel 0\ncrosshair 0\n";
					Files.writeString(autoexec, autoexecContent, StandardOpenOption.CREATE);
				}
			} catch (Exception ignored) {}

			return true;
		} catch (Exception e) {
			HL2Craft.LOG.error("HL2Craft: Failed to install addon: {}", e.getMessage());
			return false;
		}
	}

	private static boolean launchHL2(Path hl2Dir) {
		Path exe = hl2Dir.resolve("hl2.exe").toAbsolutePath().normalize();
		try {
			try (var processes = ProcessHandle.allProcesses()) {
				if (processes.anyMatch(p -> p.info().command().map(Path::of)
						.filter(exe::equals).isPresent())) return true;
			}
			HL2Craft.LOG.info("HL2Craft: Launching {}", exe);
			new ProcessBuilder(exe.toString(), "-game", "hl2", "-windowed", "-noborder")
				.directory(exe.getParent().toFile())
				.start();
			return true;
		} catch (Exception e) {
			HL2Craft.LOG.error("HL2Craft: Failed to start {}", exe, e);
			return false;
		}
	}

	public static void openUrl(String url) {
		try {
			new ProcessBuilder("cmd", "/c", "start", url).start();
		} catch (Exception ignored) {}
	}

	public static Path browseForHL2Folder() {
		try {
			String script = "[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false); Add-Type -AssemblyName System.Windows.Forms; $f = New-Object System.Windows.Forms.FolderBrowserDialog; $f.Description = 'Выберите папку Half-Life 2'; if ($f.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) { Write-Output $f.SelectedPath }";
			Process proc = new ProcessBuilder("powershell", "-NoProfile", "-STA", "-Command", script).start();
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
				String line = reader.readLine();
				if (line != null && !line.isBlank()) {
					Path selected = gameDirectory(line);
					if (selected != null) {
						setHL2Dir(selected);
						return selected;
					}
				}
			}
		} catch (Exception ignored) {}
		return null;
	}

	public static void checkAndProceed(Minecraft minecraft, Runnable onComplete) {
		Path hl2Dir = findHL2Dir();
		String error = null;
		if (isReShadeInstalled(hl2Dir)) {
			if (!installOrUpdateAddon(hl2Dir)) {
				error = "Ошибка установки аддона. Проверьте права записи и latest.log.";
			} else if (!launchHL2(hl2Dir)) {
				error = "Не удалось запустить hl2.exe. Подробности в latest.log.";
			} else {
				onComplete.run();
				return;
			}
		}
		minecraft.gui.setScreen(new HL2SetupScreen(minecraft, onComplete, hl2Dir, error));
	}
}
