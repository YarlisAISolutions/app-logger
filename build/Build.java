/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.spi.ToolProvider;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The App Logger build. A JDK is the only tool: no Maven, no Gradle, no downloads.
 *
 * <pre>
 * java build/Build.java [targets…] [options…]
 * </pre>
 *
 * Run {@code java build/Build.java help} for targets and options. Every output goes
 * to {@code <project>/out/}. The JDK tools ({@code javac}, {@code jar}, {@code jdeps},
 * {@code jlink}) run in-process through {@link ToolProvider}, and the {@code .tar.gz} and
 * {@code .zip} archives are written in Java. The only external programs are {@code git}
 * (optional, for the commit id) and the forked test JVM.
 */
public final class Build {

    private static final String MAIN_CLASS = "com.yarlis.applogger.cli.Main";
    private static final String TEST_MAIN = "com.yarlis.applogger.testkit.TestMain";
    private static final String MODULE_NAME = "com.yarlis.applogger";
    private static final String PACKAGE_DIR = "com/yarlis/applogger";
    /** The agent skill in {@code skills/} that is bundled into the JAR. */
    private static final String SKILL_NAME = "app-logger";
    private static final String VENDOR = "Yarlis AI Solutions";
    private static final List<String> RUNTIME_MODULES = List.of("java.base", "jdk.httpserver", "jdk.charsets");
    private static final int BASE_RELEASE = 17;
    private static final int OVERLAY_RELEASE = 22;

    /** Targets in the order they always run, whatever order they were given in. */
    private static final List<String> TARGET_ORDER = List.of("clean", "compile", "jar", "test", "dist");

    private final Path root;
    private final Path out;
    private final String testFilter;
    private final Path testJava;
    private final int buildFeature = Runtime.version().feature();
    private String version;

    private Build(Path root, String testFilter, Path testJava) {
        this.root = root;
        this.out = root.resolve("out");
        this.testFilter = testFilter;
        this.testJava = testJava;
    }

    // ====================================================================== entry point

    public static void main(String[] args) {
        try {
            System.exit(run(args));
        } catch (UsageException e) {
            System.err.println("error: " + e.getMessage());
            System.err.println("Run 'java build/Build.java help' for usage.");
            System.exit(2);
        } catch (BuildException e) {
            System.err.println();
            System.err.println("BUILD FAILED: " + e.getMessage());
            System.exit(1);
        } catch (IOException | RuntimeException e) {
            System.err.println();
            System.err.println("BUILD FAILED: " + e);
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static int run(String[] args) throws IOException {
        Set<String> requested = new LinkedHashSet<>();
        String project = null;
        String testFilter = null;
        String testJava = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            String name = arg;
            String value = null;
            if (arg.startsWith("--") && arg.contains("=")) {
                name = arg.substring(0, arg.indexOf('='));
                value = arg.substring(arg.indexOf('=') + 1);
            }
            switch (name) {
                case "--project":
                    project = value != null ? value : optionValue(args, ++i, name);
                    break;
                case "--tests":
                    testFilter = value != null ? value : optionValue(args, ++i, name);
                    break;
                case "--test-java":
                    testJava = value != null ? value : optionValue(args, ++i, name);
                    break;
                case "help":
                case "--help":
                case "-h":
                    printHelp();
                    return 0;
                case "all":
                    requested.addAll(List.of("clean", "compile", "jar", "test"));
                    break;
                default:
                    if (!TARGET_ORDER.contains(arg)) {
                        throw new UsageException("unknown target or option '" + arg + "'");
                    }
                    requested.add(arg);
            }
        }
        if (requested.isEmpty()) {
            requested.addAll(List.of("clean", "compile", "jar", "test"));
        }

        Path root = projectRoot(project);
        Path javaHome = testJava == null ? null : Path.of(testJava).toAbsolutePath().normalize();
        Build build = new Build(root, testFilter, javaHome);
        build.execute(withDependencies(requested));
        return 0;
    }

    private static String optionValue(String[] args, int index, String option) {
        if (index >= args.length || args[index].isBlank()) {
            throw new UsageException(option + " needs a value");
        }
        return args[index];
    }

    /** jar needs compile; test and dist need jar. Returns the targets in execution order. */
    private static List<String> withDependencies(Set<String> requested) {
        Set<String> all = new LinkedHashSet<>(requested);
        if (all.contains("test") || all.contains("dist")) {
            all.add("jar");
        }
        if (all.contains("jar")) {
            all.add("compile");
        }
        List<String> ordered = new ArrayList<>();
        for (String target : TARGET_ORDER) {
            if (all.contains(target)) {
                ordered.add(target);
            }
        }
        return ordered;
    }

    private static void printHelp() {
        System.out.println(String.join(System.lineSeparator(),
                "App Logger build - a JDK is the only tool.",
                "",
                "Usage: java build/Build.java [targets...] [options...]",
                "",
                "Targets (run in dependency order; default: all):",
                "  clean     delete out/",
                "  compile   javac --release 17 -> out/classes (+ Java 22 overlay -> out/classes-22 on JDK 22+)",
                "  jar       out/applogger.jar (multi-release)                      [needs compile]",
                "  test      compile src/test/java, run TestMain in a forked JVM    [needs jar]",
                "  dist      jlink runtime + out/dist/applogger-<version>-<os>-<arch>",
                "            and its .tar.gz (.zip on Windows) + .sha256              [needs jar]",
                "  all       clean compile jar test",
                "  help      print this help",
                "",
                "Options:",
                "  --project <dir>       project root (default: parent of build/, else current directory)",
                "  --tests <filter>      run only tests whose Class.method contains <filter> (comma-separated)",
                "  --test-java <home>    run the tests with the Java installed at <home> (e.g. a JDK 17)",
                "",
                "Environment:",
                "  SOURCE_DATE_EPOCH     fixed build timestamp (reproducible builds)",
                "  GITHUB_SHA            commit id recorded in version.properties",
                "",
                "Examples:",
                "  java build/Build.java                     clean build + tests",
                "  java build/Build.java all dist            ... and the release archive",
                "  java build/Build.java test --tests Tail   only tests matching 'Tail'"));
    }

    // ====================================================================== targets

    private void execute(List<String> targets) throws IOException {
        long started = System.nanoTime();
        System.out.println("App Logger build: " + String.join(" ", targets));
        System.out.println("  project " + root);
        System.out.println("  JDK     " + Runtime.version() + " (" + System.getProperty("java.home") + ")");
        version = readVersion();
        System.out.println("  version " + version);
        String ambientClassPath = System.getenv("CLASSPATH");
        if (ambientClassPath != null && !ambientClassPath.isBlank()) {
            System.out.println("  note    the CLASSPATH environment variable is set; this build does not use it");
        }
        for (String target : targets) {
            System.out.println();
            System.out.println("==> " + target);
            switch (target) {
                case "clean" -> clean();
                case "compile" -> compile();
                case "jar" -> jar();
                case "test" -> test();
                case "dist" -> dist();
                default -> throw new IllegalStateException(target);
            }
        }
        System.out.printf("%nBUILD SUCCESSFUL in %.1f s%n", (System.nanoTime() - started) / 1e9);
    }

    private void clean() throws IOException {
        deleteTree(out);
        System.out.println("deleted " + root.relativize(out));
    }

    private void compile() throws IOException {
        Path classes = out.resolve("classes");
        deleteTree(classes);
        Files.createDirectories(classes);

        List<String> sources = javaSources(root.resolve("src/main/java"));
        if (sources.isEmpty()) {
            throw new BuildException("no sources found in src/main/java");
        }
        List<String> args = new ArrayList<>(List.of(
                "--release", String.valueOf(BASE_RELEASE),
                "-Xlint:all", "-Werror", "-proc:none",
                "-encoding", "UTF-8",
                // Always name the class path. Without -cp javac takes the CLASSPATH of the machine, and one
                // stale entry there (an IBM Db2 client install can leave one) is a [path] warning that
                // -Werror turns into a failed build. The project has no dependencies: only its own output.
                "-cp", classes.toString(),
                "-d", classes.toString()));
        args.addAll(sources);
        runTool("javac", args);
        System.out.println("compiled " + sources.size() + " sources -> " + root.relativize(classes));

        int copied = copyTree(root.resolve("src/main/resources"), classes);
        System.out.println("copied " + copied + " resources");
        int skillFiles = bundleSkill(classes.resolve(PACKAGE_DIR).resolve("skill"));
        System.out.println("bundled " + skillFiles + " agent skill files from skills/" + SKILL_NAME);
        // 'applogger upgrade' runs this copy of the installer (Linux, macOS).
        Path installer = root.resolve("install.sh");
        if (!Files.isRegularFile(installer)) {
            throw new BuildException("installer missing: install.sh");
        }
        Path bundledInstaller = classes.resolve(PACKAGE_DIR).resolve("install").resolve("install.sh");
        Files.createDirectories(bundledInstaller.getParent());
        Files.copy(installer, bundledInstaller, StandardCopyOption.REPLACE_EXISTING);

        writeVersionProperties(classes.resolve(PACKAGE_DIR).resolve("version.properties"));

        compileOverlay(classes);
    }

    /**
     * Copies the agent skill {@code skills/app-logger} into the classes directory, so that
     * {@code applogger skill install} works offline and always installs the skill that
     * matches the JAR. Also writes {@code index.txt}, one '/'-separated relative path per
     * line, because the contents of a JAR cannot be listed portably at run time.
     *
     * @return the number of files bundled
     */
    private int bundleSkill(Path target) throws IOException {
        Path source = root.resolve("skills").resolve(SKILL_NAME);
        if (!Files.isRegularFile(source.resolve("SKILL.md"))) {
            throw new BuildException("agent skill missing: skills/" + SKILL_NAME + "/SKILL.md");
        }
        Path destination = target.resolve(SKILL_NAME);
        List<String> index = new ArrayList<>();
        for (Path file : sortedTree(source, false)) {
            String relative = toSlashes(source.relativize(file));
            Path to = destination.resolve(source.relativize(file).toString());
            Files.createDirectories(to.getParent());
            Files.copy(file, to, StandardCopyOption.REPLACE_EXISTING);
            index.add(relative);
        }
        Files.writeString(target.resolve("index.txt"), String.join("\n", index) + "\n", StandardCharsets.UTF_8);
        return index.size();
    }

    /** Compiles {@code src/main/java22} into {@code out/classes-22} when the JDK can. */
    private void compileOverlay(Path classes) throws IOException {
        Path overlay = out.resolve("classes-" + OVERLAY_RELEASE);
        deleteTree(overlay);
        List<String> sources = javaSources(root.resolve("src/main/java" + OVERLAY_RELEASE));
        if (sources.isEmpty()) {
            System.out.println("Java " + OVERLAY_RELEASE + " overlay skipped: no sources in src/main/java"
                    + OVERLAY_RELEASE);
            return;
        }
        if (buildFeature < OVERLAY_RELEASE) {
            System.out.println("Java " + OVERLAY_RELEASE + " overlay skipped: build JDK is " + buildFeature
                    + " (needs " + OVERLAY_RELEASE + "+); the JAR will not contain the native Windows service host");
            return;
        }
        Files.createDirectories(overlay);
        List<String> args = new ArrayList<>(List.of(
                "--release", String.valueOf(OVERLAY_RELEASE),
                // FFM downcalls are "restricted methods"; the JAR grants native access in its manifest.
                "-Xlint:all,-restricted", "-Werror", "-proc:none",
                "-encoding", "UTF-8",
                "-cp", classes.toString(),
                "-d", overlay.toString()));
        args.addAll(sources);
        runTool("javac", args);
        System.out.println("compiled " + sources.size() + " Java " + OVERLAY_RELEASE + " overlay sources -> "
                + root.relativize(overlay));
    }

    private void jar() throws IOException {
        Path classes = out.resolve("classes");
        Path overlay = out.resolve("classes-" + OVERLAY_RELEASE);
        Path jar = out.resolve("applogger.jar");
        Files.deleteIfExists(jar);

        // LICENSE and NOTICE go under META-INF/, so stage them in their own tree.
        Path extra = out.resolve("jar-extra");
        deleteTree(extra);
        Path metaInf = Files.createDirectories(extra.resolve("META-INF"));
        for (String name : List.of("LICENSE", "NOTICE")) {
            Path file = root.resolve(name);
            if (!Files.isRegularFile(file)) {
                throw new BuildException(name + " is missing from the project root");
            }
            Files.copy(file, metaInf.resolve(name));
        }

        Path manifest = out.resolve("MANIFEST.MF");
        Files.writeString(manifest, String.join("\n",
                "Manifest-Version: 1.0",
                "Main-Class: " + MAIN_CLASS,
                "Multi-Release: true",
                "Enable-Native-Access: ALL-UNNAMED",
                "Automatic-Module-Name: " + MODULE_NAME,
                "Implementation-Title: App Logger",
                "Implementation-Version: " + version,
                "Implementation-Vendor: " + VENDOR,
                "Created-By: " + Runtime.version() + " (" + System.getProperty("java.vendor") + ") + build/Build.java",
                "", ""), StandardCharsets.UTF_8);

        List<String> args = new ArrayList<>(List.of("--create", "--file", jar.toString(),
                "--manifest", manifest.toString()));
        Instant epoch = sourceDateEpoch();
        if (epoch != null && buildFeature >= 19) {
            args.addAll(List.of("--date", epoch.toString()));
        }
        // Files are listed one by one in sorted order so the entry order is stable.
        addSortedFiles(args, extra);
        addSortedFiles(args, classes);
        boolean multiRelease = Files.isDirectory(overlay);
        if (multiRelease) {
            args.addAll(List.of("--release", String.valueOf(OVERLAY_RELEASE)));
            addSortedFiles(args, overlay);
        }
        runTool("jar", args);
        System.out.printf("wrote %s (%s)%s%n", root.relativize(jar), size(Files.size(jar)),
                multiRelease ? " with META-INF/versions/" + OVERLAY_RELEASE : "");
    }

    private void test() throws IOException {
        Path testClasses = out.resolve("test-classes");
        deleteTree(testClasses);
        Files.createDirectories(testClasses);
        List<String> sources = javaSources(root.resolve("src/test/java"));
        if (sources.isEmpty()) {
            throw new BuildException("no sources found in src/test/java");
        }
        List<String> args = new ArrayList<>(List.of(
                "--release", String.valueOf(BASE_RELEASE),
                "-Xlint:all", "-proc:none",
                "-encoding", "UTF-8",
                "-cp", out.resolve("classes").toString(),
                "-d", testClasses.toString()));
        args.addAll(sources);
        runTool("javac", args);
        copyTree(root.resolve("src/test/resources"), testClasses);
        System.out.println("compiled " + sources.size() + " test sources -> " + root.relativize(testClasses));

        // The JAR (not out/classes) goes on the class path so the multi-release overlay is what is tested.
        Path javaHome = testJava != null ? testJava : Path.of(System.getProperty("java.home"));
        Path launcher = javaHome.resolve("bin").resolve(isWindows() ? "java.exe" : "java");
        if (!Files.isRegularFile(launcher)) {
            throw new BuildException("no java launcher at " + launcher + " (check --test-java)");
        }
        int feature = testJava == null ? buildFeature : featureVersionOf(javaHome);
        if (feature < BASE_RELEASE) {
            throw new BuildException("tests need Java " + BASE_RELEASE + "+, but " + javaHome + " is Java " + feature);
        }

        List<String> command = new ArrayList<>();
        command.add(launcher.toString());
        if (feature >= OVERLAY_RELEASE) {
            command.add("--enable-native-access=ALL-UNNAMED");
        }
        command.add("-Dfile.encoding=UTF-8");
        command.add("-cp");
        command.add(out.resolve("applogger.jar") + File.pathSeparator + testClasses);
        command.add(TEST_MAIN);
        if (testFilter != null) {
            for (String filter : testFilter.split(",")) {
                if (!filter.isBlank()) {
                    command.add(filter.trim());
                }
            }
        }
        System.out.println("running tests on Java " + feature + " (" + javaHome + ")");
        System.out.println();
        int exit = runProcess(command, root, 0);
        if (exit != 0) {
            throw new BuildException("tests failed (TestMain exit code " + exit + ")");
        }
    }

    private void dist() throws IOException {
        Path jar = out.resolve("applogger.jar");
        String name = "applogger-" + version + "-" + osId() + "-" + archId();
        Path distRoot = out.resolve("dist");
        Path home = distRoot.resolve(name);
        deleteTree(home);
        for (String suffix : List.of(".tar.gz", ".zip", ".tar.gz.sha256", ".zip.sha256")) {
            Files.deleteIfExists(distRoot.resolve(name + suffix));
        }
        Files.createDirectories(home);

        checkModuleDependencies(jar);
        Path runtime = home.resolve("runtime");
        linkRuntime(runtime);

        Path bin = Files.createDirectories(home.resolve("bin"));
        for (String launcher : List.of("applogger", "applogger.bat")) {
            Path source = root.resolve("src/dist/bin").resolve(launcher);
            if (!Files.isRegularFile(source)) {
                throw new BuildException("launcher missing: " + root.relativize(source));
            }
            Files.copy(source, bin.resolve(launcher));
        }
        makeExecutable(bin.resolve("applogger"));

        Files.copy(jar, Files.createDirectories(home.resolve("lib")).resolve("applogger.jar"));

        Path example = root.resolve("src/dist/conf/applogger.conf.example");
        if (Files.isRegularFile(example)) {
            Files.copy(example, Files.createDirectories(home.resolve("conf")).resolve(example.getFileName()));
        } else {
            System.out.println("warning: src/dist/conf/applogger.conf.example not found; conf/ left out");
        }
        for (String doc : List.of("LICENSE", "NOTICE", "README.md")) {
            Path file = root.resolve(doc);
            if (Files.isRegularFile(file)) {
                Files.copy(file, home.resolve(doc));
            } else if (!doc.equals("README.md")) {
                throw new BuildException(doc + " is missing from the project root");
            } else {
                System.out.println("warning: README.md not found; left out of the distribution");
            }
        }

        Path archive = isWindows()
                ? zip(distRoot, name)
                : tarGz(distRoot, name);
        Path checksum = archive.resolveSibling(archive.getFileName() + ".sha256");
        Files.writeString(checksum, sha256(archive) + "  " + archive.getFileName() + "\n", StandardCharsets.UTF_8);

        System.out.println();
        System.out.println("distribution " + root.relativize(home) + " (" + size(treeSize(home)) + ")");
        System.out.println("  runtime    " + size(treeSize(runtime)));
        System.out.println("  archive    " + archive + " (" + size(Files.size(archive)) + ")");
        System.out.println("  checksum   " + checksum.getFileName());
    }

    // ====================================================================== dist helpers

    /** Fails when the JAR needs a JDK module that the bundled runtime would not contain. */
    private void checkModuleDependencies(Path jar) {
        String deps = runTool("jdeps", List.of("--print-module-deps", "--multi-release",
                String.valueOf(buildFeature), jar.toString())).trim();
        List<String> missing = new ArrayList<>();
        for (String module : deps.split(",")) {
            String trimmed = module.trim();
            if (!trimmed.isEmpty() && !RUNTIME_MODULES.contains(trimmed)) {
                missing.add(trimmed);
            }
        }
        if (!missing.isEmpty()) {
            throw new BuildException("applogger.jar needs JDK modules outside the runtime image " + RUNTIME_MODULES
                    + ": " + missing + " (only java.base, jdk.httpserver and jdk.charsets are allowed)");
        }
        System.out.println("jdeps: " + deps + " (allowed: " + String.join(",", RUNTIME_MODULES) + ")");
    }

    private void linkRuntime(Path runtime) {
        List<String> args = new ArrayList<>();
        Path jmods = Path.of(System.getProperty("java.home"), "jmods");
        if (Files.isDirectory(jmods)) {
            args.addAll(List.of("--module-path", jmods.toString()));
        } else {
            // Temurin 24+ ships no jmods; jlink then links from the run-time image itself.
            System.out.println("no jmods directory: linking from the run-time image");
        }
        // On Linux --strip-debug also strips native symbols, which runs 'objcopy' (binutils).
        // Without it (e.g. a slim container image) strip only the Java debug attributes.
        String strip = "--strip-debug";
        if (osId().equals("linux") && !onPath("objcopy")) {
            strip = "--strip-java-debug-attributes";
            System.out.println("objcopy not found (binutils): using " + strip + " instead of --strip-debug");
        }
        args.addAll(List.of(
                "--add-modules", String.join(",", RUNTIME_MODULES),
                strip, "--no-header-files", "--no-man-pages",
                "--compress", buildFeature >= 21 ? "zip-6" : "2",
                "--output", runtime.toString()));
        runTool("jlink", args);
        System.out.println("linked runtime -> " + root.relativize(runtime));
    }

    /**
     * Writes {@code <name>.tar.gz} in Java (ustar format), never with the system tar: every entry
     * is owned by root (uid/gid 0, no user or group names), modes are normalised to 0755/0644,
     * symbolic links are stored as links, entries are sorted and share one timestamp, and the gzip
     * header carries no timestamp. With SOURCE_DATE_EPOCH set the archive is byte-for-byte
     * reproducible, and {@code sudo tar xzf} never hands the files to an unrelated local account.
     */
    private Path tarGz(Path distRoot, String name) throws IOException {
        Path archive = distRoot.resolve(name + ".tar.gz");
        Files.deleteIfExists(archive);
        Path home = distRoot.resolve(name);
        Instant epoch = sourceDateEpoch();
        long mtime = (epoch != null ? epoch : Instant.now()).getEpochSecond();

        List<Path> paths = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(home)) { // does not follow symbolic links
            walk.filter(path -> !path.equals(home)).forEach(paths::add);
        }
        paths.sort((a, b) -> toSlashes(home.relativize(a)).compareTo(toSlashes(home.relativize(b))));

        try (OutputStream file = Files.newOutputStream(archive);
             GZIPOutputStream gzip = new GZIPOutputStream(file, 64 * 1024)) {
            writeTarHeader(gzip, name + "/", TAR_DIRECTORY, 0755, 0, mtime, "");
            for (Path path : paths) {
                String entryName = name + "/" + toSlashes(home.relativize(path));
                if (Files.isSymbolicLink(path)) {
                    String target = toSlashes(Files.readSymbolicLink(path));
                    writeTarHeader(gzip, entryName, TAR_SYMLINK, 0777, 0, mtime, target);
                } else if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    writeTarHeader(gzip, entryName + "/", TAR_DIRECTORY, 0755, 0, mtime, "");
                } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    long size = Files.size(path);
                    int mode = isExecutableFile(home, path) ? 0755 : 0644;
                    writeTarHeader(gzip, entryName, TAR_FILE, mode, size, mtime, "");
                    long copied = Files.copy(path, gzip);
                    if (copied != size) {
                        throw new BuildException(entryName + " changed size while it was archived");
                    }
                    int padding = (int) ((TAR_BLOCK - size % TAR_BLOCK) % TAR_BLOCK);
                    gzip.write(new byte[padding]);
                } else {
                    throw new BuildException("cannot archive " + entryName + ": not a file, directory or symbolic link");
                }
            }
            gzip.write(new byte[2 * TAR_BLOCK]); // end-of-archive marker
        }
        return archive;
    }

    private static final int TAR_BLOCK = 512;
    private static final byte TAR_FILE = '0';
    private static final byte TAR_SYMLINK = '2';
    private static final byte TAR_DIRECTORY = '5';
    /** Largest size a 12-byte octal ustar field holds: 8 GiB - 1. */
    private static final long TAR_MAX_SIZE = 077777777777L;

    /** Writes one 512-byte ustar header owned by root (uid/gid 0, empty user and group names). */
    private static void writeTarHeader(OutputStream out, String name, byte type, int mode, long size, long mtime,
                                       String linkName) throws IOException {
        if (size > TAR_MAX_SIZE) {
            throw new BuildException(name + " is larger than 8 GiB, which the ustar format cannot store");
        }
        byte[] header = new byte[TAR_BLOCK];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        byte[] prefix = new byte[0];
        if (nameBytes.length > 100) {
            // Split at a '/' so that prefix <= 155 bytes and name <= 100 bytes.
            int split = -1;
            for (int i = nameBytes.length - 1; i > 0; i--) {
                if (nameBytes[i] == '/' && i < nameBytes.length - 1 && i <= 155 && nameBytes.length - i - 1 <= 100) {
                    split = i;
                    break;
                }
            }
            if (split < 0) {
                throw new BuildException("path too long for a ustar archive (name 100 + prefix 155 bytes): " + name);
            }
            prefix = Arrays.copyOfRange(nameBytes, 0, split);
            nameBytes = Arrays.copyOfRange(nameBytes, split + 1, nameBytes.length);
        }
        byte[] linkBytes = linkName.getBytes(StandardCharsets.UTF_8);
        if (linkBytes.length > 100) {
            throw new BuildException("symbolic link target too long for a ustar archive (100 bytes): "
                    + name + " -> " + linkName);
        }
        put(header, 0, nameBytes);
        putOctal(header, 100, 8, mode);
        putOctal(header, 108, 8, 0);          // uid
        putOctal(header, 116, 8, 0);          // gid
        putOctal(header, 124, 12, size);
        putOctal(header, 136, 12, mtime);
        Arrays.fill(header, 148, 156, (byte) ' '); // checksum is computed with this field as spaces
        header[156] = type;
        put(header, 157, linkBytes);
        put(header, 257, "ustar\0".getBytes(StandardCharsets.US_ASCII));
        put(header, 263, "00".getBytes(StandardCharsets.US_ASCII));
        // uname (265) and gname (297) stay empty: numeric ownership only.
        putOctal(header, 329, 8, 0);          // devmajor
        putOctal(header, 337, 8, 0);          // devminor
        put(header, 345, prefix);
        long checksum = 0;
        for (byte b : header) {
            checksum += b & 0xFF;
        }
        put(header, 148, String.format(Locale.ROOT, "%06o\0 ", checksum).getBytes(StandardCharsets.US_ASCII));
        out.write(header);
    }

    private static void put(byte[] header, int offset, byte[] value) {
        System.arraycopy(value, 0, header, offset, value.length);
    }

    /** Zero-padded octal number followed by a NUL, filling a field of {@code width} bytes. */
    private static void putOctal(byte[] header, int offset, int width, long value) {
        String digits = String.format(Locale.ROOT, "%0" + (width - 1) + "o", value);
        if (digits.length() > width - 1) {
            throw new BuildException("value " + value + " does not fit a " + width + "-byte tar field");
        }
        put(header, offset, digits.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Whether a file is archived with mode 0755: its owner-execute bit where the file system has
     * POSIX permissions, else (Windows) {@code bin/applogger} and everything in {@code runtime/bin}.
     */
    private static boolean isExecutableFile(Path home, Path file) throws IOException {
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            return Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)
                    .contains(PosixFilePermission.OWNER_EXECUTE);
        }
        String relative = toSlashes(home.relativize(file));
        return relative.equals("bin/applogger") || relative.startsWith("runtime/bin/");
    }

    private Path zip(Path distRoot, String name) throws IOException {
        Path archive = distRoot.resolve(name + ".zip");
        Files.deleteIfExists(archive);
        Path home = distRoot.resolve(name);
        Instant epoch = sourceDateEpoch();
        try (OutputStream file = Files.newOutputStream(archive);
             ZipOutputStream zip = new ZipOutputStream(file)) {
            for (Path path : sortedTree(home, true)) {
                String entryName = name + "/" + toSlashes(home.relativize(path));
                boolean directory = Files.isDirectory(path);
                ZipEntry entry = new ZipEntry(directory ? entryName + "/" : entryName);
                FileTime time = epoch != null ? FileTime.from(epoch) : Files.getLastModifiedTime(path);
                entry.setLastModifiedTime(time);
                zip.putNextEntry(entry);
                if (!directory) {
                    Files.copy(path, zip);
                }
                zip.closeEntry();
            }
        }
        return archive;
    }

    // ====================================================================== project facts

    /** {@code --project}, else the parent of the directory holding Build.java, else the current directory. */
    private static Path projectRoot(String option) {
        Path root;
        if (option != null) {
            root = Path.of(option);
        } else {
            Path script = buildScript();
            root = script != null && script.getParent() != null && script.getParent().getParent() != null
                    ? script.getParent().getParent()
                    : Path.of("");
        }
        root = root.toAbsolutePath().normalize();
        if (!Files.isRegularFile(root.resolve("VERSION"))) {
            throw new UsageException("no VERSION file in " + root + " - pass --project <dir>");
        }
        return root;
    }

    /** Location of Build.java when run with the source launcher ({@code java build/Build.java}). */
    private static Path buildScript() {
        try {
            CodeSource source = Build.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                Path path = Path.of(source.getLocation().toURI());
                if (path.getFileName() != null && path.getFileName().toString().equals("Build.java")) {
                    return path;
                }
            }
        } catch (java.net.URISyntaxException | RuntimeException ignored) {
            // fall through to the command line
        }
        String command = System.getProperty("sun.java.command", "");
        for (String token : command.split(" ")) {
            if (token.endsWith("Build.java")) {
                return Path.of(token);
            }
        }
        return null;
    }

    private String readVersion() throws IOException {
        String value = Files.readString(root.resolve("VERSION"), StandardCharsets.UTF_8).trim();
        if (!value.matches("[0-9]+\\.[0-9]+\\.[0-9]+([-+][0-9A-Za-z.+-]+)?")) {
            throw new BuildException("VERSION must hold a semantic version such as 0.1.0, found '" + value + "'");
        }
        return value;
    }

    private void writeVersionProperties(Path file) throws IOException {
        Instant epoch = sourceDateEpoch();
        Instant built = epoch != null ? epoch : Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String commit = commitId();
        Files.createDirectories(file.getParent());
        // Written by hand: Properties.store() adds a timestamp comment, which defeats reproducible builds.
        Files.writeString(file, "version=" + version + "\n" + "built=" + built + "\n" + "commit=" + commit + "\n",
                StandardCharsets.ISO_8859_1);
        System.out.println("version.properties: version=" + version + " built=" + built + " commit=" + commit);
    }

    private String commitId() {
        String sha = System.getenv("GITHUB_SHA");
        if (sha != null && sha.trim().length() >= 7) {
            sha = sha.trim();
            return sha.substring(0, Math.min(12, sha.length()));
        }
        try {
            Process process = new ProcessBuilder("git", "rev-parse", "--short=12", "HEAD")
                    .directory(root.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            String output;
            try (InputStream in = process.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
            }
            if (process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0
                    && output.matches("[0-9a-f]{7,40}")) {
                return output;
            }
            process.destroyForcibly();
        } catch (IOException e) {
            // git is not installed
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "unknown";
    }

    private static Instant sourceDateEpoch() {
        String value = System.getenv("SOURCE_DATE_EPOCH");
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.ofEpochSecond(Long.parseLong(value.trim()));
        } catch (NumberFormatException e) {
            throw new BuildException("SOURCE_DATE_EPOCH must be seconds since 1970, found '" + value + "'");
        }
    }

    /** Feature version of the Java installed at {@code home}, read from its {@code release} file. */
    private static int featureVersionOf(Path home) throws IOException {
        Path release = home.resolve("release");
        if (!Files.isRegularFile(release)) {
            throw new BuildException("not a Java installation (no 'release' file): " + home);
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(release)) {
            props.load(in);
        }
        String value = props.getProperty("JAVA_VERSION", "").replace("\"", "").trim();
        String[] parts = value.split("[.+-]");
        try {
            int major = Integer.parseInt(parts[0]);
            return major == 1 && parts.length > 1 ? Integer.parseInt(parts[1]) : major;
        } catch (NumberFormatException e) {
            throw new BuildException("cannot read JAVA_VERSION from " + release + ": '" + value + "'");
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    /** {@code linux}, {@code macos} or {@code windows}, as used in archive names. */
    private static String osId() {
        String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (name.startsWith("mac") || name.contains("darwin")) {
            return "macos";
        }
        if (name.startsWith("windows")) {
            return "windows";
        }
        if (name.contains("linux")) {
            return "linux";
        }
        throw new BuildException("unsupported operating system for a distribution: " + name);
    }

    /** {@code x64} or {@code arm64}, as used in archive names. */
    private static String archId() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return switch (arch) {
            case "amd64", "x86_64", "x64" -> "x64";
            case "aarch64", "arm64" -> "arm64";
            default -> throw new BuildException("unsupported CPU architecture for a distribution: " + arch);
        };
    }

    /** True when an executable named {@code program} is on the PATH. */
    private static boolean onPath(String program) {
        String path = System.getenv("PATH");
        if (path == null) {
            return false;
        }
        for (String dir : path.split(File.pathSeparator)) {
            if (!dir.isBlank() && Files.isExecutable(Path.of(dir, program))) {
                return true;
            }
        }
        return false;
    }

    // ====================================================================== tool + process helpers

    /** Runs a JDK tool in-process, echoes its output and returns its standard output. Fails on a non-zero exit. */
    private static String runTool(String name, List<String> args) {
        ToolProvider tool = ToolProvider.findFirst(name).orElseThrow(() -> new BuildException(
                "the '" + name + "' tool is not available - run the build with a full JDK, not a JRE"));
        StringWriter stdout = new StringWriter();
        StringWriter stderr = new StringWriter();
        int exit;
        try (PrintWriter outWriter = new PrintWriter(stdout); PrintWriter errWriter = new PrintWriter(stderr)) {
            exit = tool.run(outWriter, errWriter, args.toArray(new String[0]));
        }
        String output = stdout.toString();
        String errors = stderr.toString();
        if (exit != 0) {
            System.out.print(output);
            System.err.print(errors);
            throw new BuildException(name + " failed with exit code " + exit);
        }
        if (!name.equals("jdeps")) {
            System.out.print(output);
        }
        System.err.print(errors);
        return output;
    }

    /** Runs an external program with inherited output and returns its exit code. A timeout of 0 means none. */
    private static int runProcess(List<String> command, Path directory, long timeoutSeconds) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).inheritIO();
        Process process = builder.start();
        try {
            if (timeoutSeconds > 0) {
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new BuildException(command.get(0) + " timed out after " + timeoutSeconds + " s");
                }
                return process.exitValue();
            }
            return process.waitFor();
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new BuildException("interrupted while running " + command.get(0));
        }
    }

    // ====================================================================== file helpers

    /** All {@code .java} files below {@code dir}, sorted; empty when the directory does not exist. */
    private static List<String> javaSources(Path dir) throws IOException {
        List<String> sources = new ArrayList<>();
        for (Path path : sortedTree(dir, false)) {
            if (path.getFileName().toString().endsWith(".java")) {
                sources.add(path.toString());
            }
        }
        return sources;
    }

    /** Appends {@code -C <dir> <file>} for every file below {@code dir}, in sorted order. */
    private static void addSortedFiles(List<String> args, Path dir) throws IOException {
        for (Path path : sortedTree(dir, false)) {
            args.add("-C");
            args.add(dir.toString());
            args.add(toSlashes(dir.relativize(path)));
        }
    }

    /** Regular files (and optionally directories) below {@code dir}, sorted by relative path with '/' separators. */
    private static List<Path> sortedTree(Path dir, boolean includeDirectories) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(path -> !path.equals(dir))
                    .filter(path -> Files.isRegularFile(path) || (includeDirectories && Files.isDirectory(path)))
                    .forEach(paths::add);
        }
        paths.sort((a, b) -> toSlashes(dir.relativize(a)).compareTo(toSlashes(dir.relativize(b))));
        return paths;
    }

    /** Copies every file below {@code from} into {@code to}; returns the number of files copied. */
    private static int copyTree(Path from, Path to) throws IOException {
        int count = 0;
        for (Path file : sortedTree(from, false)) {
            Path target = to.resolve(from.relativize(file).toString());
            Files.createDirectories(target.getParent());
            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
            count++;
        }
        return count;
    }

    /** Deletes a directory tree; read-only files (jlink marks some on Windows) are made writable first. */
    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) {
                    throw error;
                }
                delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void delete(Path path) throws IOException {
        try {
            Files.delete(path);
        } catch (AccessDeniedException e) {
            if (!path.toFile().setWritable(true)) {
                throw e;
            }
            Files.delete(path);
        }
    }

    private static void makeExecutable(Path file) throws IOException {
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Set<PosixFilePermission> permissions = new TreeSet<>(Files.getPosixFilePermissions(file));
            permissions.addAll(Arrays.asList(PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_EXECUTE));
            Files.setPosixFilePermissions(file, permissions);
        }
    }

    private static long treeSize(Path dir) throws IOException {
        long total = 0;
        for (Path file : sortedTree(dir, false)) {
            total += Files.size(file);
        }
        return total;
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String toSlashes(Path relative) {
        return relative.toString().replace('\\', '/');
    }

    private static String size(long bytes) {
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    // ====================================================================== errors

    /** A build step failed; the message says what and why. Exit code 1. */
    private static final class BuildException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        BuildException(String message) {
            super(message);
        }
    }

    /** The command line was wrong. Exit code 2. */
    private static final class UsageException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }
}
