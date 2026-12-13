/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * {@code applogger skill}: installs the App Logger agent skill (SPEC §7) for AI coding
 * agents. The skill is the open Agent Skills format: a folder with a {@code SKILL.md}.
 * It is bundled in the JAR, so installing needs no network and always matches this
 * version of App Logger.
 */
final class SkillCommand {

    /** The skill's name, which is also the name of the folder it is installed as. */
    static final String SKILL = "app-logger";

    private static final String RESOURCES = "/com/yarlis/applogger/skill/";

    /** A coding agent and the directories it reads skills from. */
    enum Agent {
        CLAUDE("claude", "Claude Code", ".claude/skills", ".claude/skills", ".claude"),
        CODEX("codex", "OpenAI Codex", ".agents/skills", ".agents/skills", ".codex"),
        CURSOR("cursor", "Cursor", ".cursor/skills", ".cursor/skills", ".cursor"),
        GEMINI("gemini", "Gemini CLI", ".gemini/skills", ".gemini/skills", ".gemini"),
        COPILOT("copilot", "GitHub Copilot", ".github/skills", ".copilot/skills", ".copilot"),
        /** The directory several agents share: Codex, Cursor, Gemini CLI, GitHub Copilot and others. */
        AGENTS("agents", "shared .agents/skills", ".agents/skills", ".agents/skills", null);

        final String id;
        final String title;
        /** Skills directory relative to a project. */
        final String projectDir;
        /** Skills directory relative to the user's home. */
        final String userDir;
        /** Directory in the user's home whose presence means the agent is in use; null for none. */
        final String marker;

        Agent(String id, String title, String projectDir, String userDir, String marker) {
            this.id = id;
            this.title = title;
            this.projectDir = projectDir;
            this.userDir = userDir;
            this.marker = marker;
        }

        boolean detected(Path home) {
            return marker != null && Files.isDirectory(home.resolve(marker));
        }

        Path directory(boolean project, Path home, Path cwd) {
            return project ? resolve(cwd, projectDir) : resolve(home, userDir);
        }

        static Agent byId(String id) {
            for (Agent agent : values()) {
                if (agent.id.equals(id)) {
                    return agent;
                }
            }
            return null;
        }
    }

    private SkillCommand() {
    }

    static int run(List<String> rawArgs, PrintStream out, PrintStream err) throws UsageException, IOException {
        return run(rawArgs, out, err, homeDirectory(System.getenv("HOME"), System.getProperty("user.home", "."),
                com.yarlis.applogger.util.Platform.isWindows()), Path.of("").toAbsolutePath());
    }

    /**
     * The home directory the coding agents use. Outside Windows that is {@code $HOME}
     * when it is set, which can differ from Java's {@code user.home} (taken from the
     * account database): containers, {@code sudo -E}, a test with its own HOME.
     */
    static Path homeDirectory(String homeVariable, String userHome, boolean windows) {
        if (!windows && homeVariable != null && !homeVariable.isBlank()) {
            try {
                Path home = Path.of(homeVariable.trim());
                if (home.isAbsolute()) {
                    return home.normalize();
                }
            } catch (RuntimeException e) {
                // not a usable path: fall through
            }
        }
        return Path.of(userHome).toAbsolutePath().normalize();
    }

    /** Test seam: the home directory and the working directory. */
    static int run(List<String> rawArgs, PrintStream out, PrintStream err, Path home, Path cwd)
            throws UsageException, IOException {
        Args args = Args.parse(rawArgs, Set.of("agent", "scope", "dir"), Set.of("force", "dry-run"), Set.of("agent"));
        List<String> words = args.positionals();
        if (words.isEmpty()) {
            throw new UsageException("'skill' needs a command: list, install, uninstall or show");
        }
        if (words.size() > 1) {
            throw new UsageException("unexpected argument '" + words.get(1) + "'");
        }
        String command = words.get(0);
        switch (command) {
            case "list":
                requireNone(args, command, "agent", "scope", "dir", "force", "dry-run");
                return list(out, home);
            case "show":
                requireNone(args, command, "agent", "scope", "dir", "force", "dry-run");
                out.print(new String(read("SKILL.md"), StandardCharsets.UTF_8));
                out.flush();
                return Main.OK;
            case "install":
                return install(args, out, err, home, cwd);
            case "uninstall":
                requireNone(args, command, "force");
                return uninstall(args, out, err, home, cwd);
            default:
                throw new UsageException("unknown skill command '" + command
                        + "' (expected list, install, uninstall or show)");
        }
    }

    private static void requireNone(Args args, String command, String... options) throws UsageException {
        for (String option : options) {
            if (args.has(option)) {
                throw new UsageException("'skill " + command + "' does not take --" + option);
            }
        }
    }

    // ------------------------------------------------------------------ list

    private static int list(PrintStream out, Path home) {
        out.println("App Logger agent skill '" + SKILL + "'. User-scope directories:");
        out.println();
        out.println(String.format(Locale.ROOT, "  %-8s  %-15s  %-8s  %-9s  %s", "AGENT", "NAME", "DETECTED",
                "INSTALLED", "DIRECTORY"));
        for (Agent agent : Agent.values()) {
            Path dir = agent.directory(false, home, home);
            String detected = agent.marker == null ? "-" : agent.detected(home) ? "yes" : "no";
            // Every agent but Claude Code also reads the shared directory.
            boolean present = isOurs(dir.resolve(SKILL)) || (agent != Agent.CLAUDE
                    && isOurs(Agent.AGENTS.directory(false, home, home).resolve(SKILL)));
            String installed = present ? "yes" : "no";
            String title = agent == Agent.AGENTS ? "(shared)" : agent.title;
            out.println(String.format(Locale.ROOT, "  %-8s  %-15s  %-8s  %-9s  %s", agent.id, title, detected,
                    installed, dir));
        }
        out.println();
        out.println("The shared directory is read by Codex, Cursor, Gemini CLI, GitHub Copilot and other agents.");
        out.println("With --scope project the skill goes into the current directory instead:");
        StringBuilder project = new StringBuilder(" ");
        for (Agent agent : Agent.values()) {
            project.append(' ').append(agent.id).append(' ').append(agent.projectDir).append(agent == Agent.AGENTS
                    ? "" : ",");
        }
        out.println(project);
        out.println();
        out.println("Install: applogger skill install [--agent NAME[,NAME...]] [--scope user|project]");
        return Main.OK;
    }

    // ------------------------------------------------------------------ install

    private static int install(Args args, PrintStream out, PrintStream err, Path home, Path cwd)
            throws UsageException, IOException {
        Targets targets = targets(args, home, cwd);
        boolean dryRun = args.flag("dry-run");
        boolean force = args.flag("force");
        List<String> files = index();

        // Check every target before writing to any, so a refusal leaves nothing half done.
        for (Path skillsDir : targets.directories.keySet()) {
            Path target = skillsDir.resolve(SKILL);
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(target)) {
                err.println("applogger: " + target + " exists and is not a directory");
                return Main.FAILURE;
            }
            if (Files.isDirectory(target) && !isOurs(target) && !isEmpty(target) && !force) {
                err.println("applogger: " + target + " already exists and is not the App Logger skill;"
                        + " use --force to write into it");
                return Main.FAILURE;
            }
            for (String file : files) {
                Path link = symbolicLinkBelow(target, file);
                if (link != null) {
                    err.println("applogger: refusing to write through a symbolic link: " + link);
                    return Main.FAILURE;
                }
            }
            String obstacle = cannotCreate(target);
            if (obstacle != null) {
                err.println("applogger: cannot write the skill to " + target + ": " + obstacle);
                return Main.FAILURE;
            }
        }

        if (targets.nothingDetected) {
            out.println("No coding agent was found in " + home + "; using the shared directory.");
            out.println("Choose one with --agent " + agentIds() + ".");
        }
        List<String> written = new ArrayList<>();
        for (Map.Entry<Path, Set<String>> entry : targets.directories.entrySet()) {
            Path target = entry.getKey().resolve(SKILL);
            if (!dryRun) {
                for (String file : files) {
                    Path destination = destination(target, file);
                    Files.createDirectories(destination.getParent());
                    Files.write(destination, read(file));
                }
            }
            written.add("  " + target + (entry.getValue().isEmpty() ? "" : "   (" + String.join(", ",
                    entry.getValue()) + ")"));
        }
        // Reported only now, when it is true.
        out.println((dryRun ? "Would install" : "Installed") + " the App Logger skill (" + files.size()
                + " files) in:");
        written.forEach(out::println);
        if (!dryRun) {
            out.println("Start a new agent session so it picks the skill up, then ask it, for example:");
            out.println("  \"Use App Logger to show me the last 50 lines of /var/log/myapp/app.log\"");
        }
        return Main.OK;
    }

    // ------------------------------------------------------------------ uninstall

    private static int uninstall(Args args, PrintStream out, PrintStream err, Path home, Path cwd)
            throws UsageException, IOException {
        Targets targets = targets(args, home, cwd);
        boolean dryRun = args.flag("dry-run");
        List<String> files = index();
        int code = Main.OK;
        for (Path skillsDir : targets.directories.keySet()) {
            Path target = skillsDir.resolve(SKILL);
            if (!Files.isDirectory(target)) {
                out.println("Not installed: " + target);
                continue;
            }
            if (!isOurs(target)) {
                err.println("applogger: " + target + " is not the App Logger skill; left untouched");
                code = Main.FAILURE;
                continue;
            }
            if (dryRun) {
                out.println("Would remove " + target);
                continue;
            }
            Path link = null;
            for (String file : files) {
                link = link != null ? link : symbolicLinkBelow(target, file);
            }
            if (link != null) {
                err.println("applogger: " + link + " is a symbolic link; " + target + " left untouched");
                code = Main.FAILURE;
                continue;
            }
            // Only the files this version ships are deleted, never a whole tree: anything
            // the user added to the folder stays. SKILL.md goes last: it is what marks the
            // folder as this skill, so a removal that stops halfway can be run again.
            List<String> ordered = new ArrayList<>(files);
            ordered.remove("SKILL.md");
            ordered.add("SKILL.md");
            Set<Path> parents = new TreeSet<>((a, b) -> b.getNameCount() != a.getNameCount()
                    ? Integer.compare(b.getNameCount(), a.getNameCount()) : a.compareTo(b));
            for (String file : ordered) {
                Path destination = destination(target, file);
                Files.deleteIfExists(destination);
                for (Path parent = destination.getParent(); parent != null && !parent.equals(target);
                        parent = parent.getParent()) {
                    parents.add(parent);
                }
            }
            parents.add(target);
            boolean left = false;
            for (Path directory : parents) {
                try {
                    Files.deleteIfExists(directory);
                } catch (DirectoryNotEmptyException e) {
                    left = true;
                }
            }
            out.println("Removed " + target + (left ? " (other files in it were kept)" : ""));
        }
        return code;
    }

    // ------------------------------------------------------------------ targets

    /** The skills directories to act on, each with the agents it serves. */
    private static final class Targets {
        final Map<Path, Set<String>> directories = new LinkedHashMap<>();
        boolean nothingDetected;

        void add(Path directory, String agentTitle) {
            Set<String> titles = directories.computeIfAbsent(directory, k -> new LinkedHashSet<>());
            if (agentTitle != null) {
                titles.add(agentTitle);
            }
        }
    }

    private static Targets targets(Args args, Path home, Path cwd) throws UsageException {
        Targets targets = new Targets();
        String dir = args.value("dir");
        if (dir != null) {
            if (args.has("agent") || args.has("scope")) {
                throw new UsageException("--dir cannot be combined with --agent or --scope");
            }
            if (dir.isBlank()) {
                throw new UsageException("--dir needs a directory");
            }
            targets.add(resolve(cwd, expandHome(dir, home)), null);
            return targets;
        }
        String scope = args.value("scope") == null ? "user" : args.value("scope");
        if (!scope.equals("user") && !scope.equals("project")) {
            throw new UsageException("--scope must be user or project");
        }
        boolean project = scope.equals("project");

        List<String> names = new ArrayList<>();
        for (String value : args.values("agent")) {
            for (String name : value.split(",")) {
                if (!name.isBlank()) {
                    names.add(name.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (names.isEmpty()) {
            names.add("auto");
        }
        for (String name : names) {
            if (name.equals("all")) {
                for (Agent agent : Agent.values()) {
                    targets.add(agent.directory(project, home, cwd), agent == Agent.AGENTS ? null : agent.title);
                }
            } else if (name.equals("auto")) {
                auto(targets, project, home, cwd);
            } else {
                Agent agent = Agent.byId(name);
                if (agent == null) {
                    throw new UsageException("unknown agent '" + name + "' (expected " + agentIds()
                            + ", auto or all)");
                }
                targets.add(agent.directory(project, home, cwd), agent == Agent.AGENTS ? null : agent.title);
            }
        }
        return targets;
    }

    /**
     * Claude Code reads only its own directory; Codex, Cursor, Gemini CLI and GitHub Copilot
     * all read the shared one. So "auto" needs at most two directories, which also keeps an
     * agent from seeing the same skill several times.
     */
    private static void auto(Targets targets, boolean project, Path home, Path cwd) {
        boolean any = false;
        if (Agent.CLAUDE.detected(home)) {
            targets.add(Agent.CLAUDE.directory(project, home, cwd), Agent.CLAUDE.title);
            any = true;
        }
        for (Agent agent : List.of(Agent.CODEX, Agent.CURSOR, Agent.GEMINI, Agent.COPILOT)) {
            if (agent.detected(home)) {
                targets.add(Agent.AGENTS.directory(project, home, cwd), agent.title);
                any = true;
            }
        }
        if (!any) {
            targets.add(Agent.AGENTS.directory(project, home, cwd), null);
            targets.nothingDetected = true;
        }
    }

    private static String agentIds() {
        List<String> ids = new ArrayList<>();
        for (Agent agent : Agent.values()) {
            ids.add(agent.id);
        }
        return String.join(", ", ids);
    }

    // ------------------------------------------------------------------ files

    private static String expandHome(String value, Path home) {
        if (value.equals("~")) {
            return home.toString();
        }
        if (value.startsWith("~/") || value.startsWith("~\\")) {
            return home.resolve(value.substring(2)).toString();
        }
        return value;
    }

    private static Path resolve(Path base, String relativeOrAbsolute) {
        return base.resolve(relativeOrAbsolute).toAbsolutePath().normalize();
    }

    /** Where bundled file {@code relative} goes below {@code target}; never outside it. */
    private static Path destination(Path target, String relative) throws IOException {
        Path destination = target.resolve(relative).normalize();
        if (!destination.startsWith(target) || destination.equals(target)) {
            throw new IOException("unexpected skill file name: " + relative);
        }
        return destination;
    }

    /**
     * The first symbolic link (or Windows directory junction) on the way from {@code target}
     * down to bundled file {@code relative}, or {@code null}. The skill folder itself may be
     * a link (some tools link an agent's folder to a shared copy); nothing below it may be,
     * or writing and deleting the skill's files would reach into whatever the link points to.
     */
    private static Path symbolicLinkBelow(Path target, String relative) throws IOException {
        Path destination = destination(target, relative);
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        Path realParent;
        try {
            realParent = target.toRealPath();
        } catch (NoSuchFileException e) {
            return null;
        }
        Path path = target;
        for (Path name : target.relativize(destination)) {
            path = path.resolve(name);
            if (Files.isSymbolicLink(path)) {
                return path;
            }
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            Path real;
            try {
                real = path.toRealPath();
            } catch (NoSuchFileException e) {
                return path;
            }
            Path realName = real.getFileName();
            if (!realParent.equals(real.getParent())
                    || realName == null
                    || !realName.toString().equalsIgnoreCase(name.toString())) {
                return path;
            }
            realParent = real;
        }
        return null;
    }

    /**
     * Why {@code target} cannot be created or written, or {@code null} when it can: the
     * nearest thing that exists on the way up must be a writable directory. Checked for
     * every target before the first file is written.
     */
    private static String cannotCreate(Path target) {
        Path existing = target;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return "no part of that path exists";
        }
        if (!Files.isDirectory(existing)) {
            return existing + " is not a directory";
        }
        if (!Files.isWritable(existing)) {
            return existing + " is not writable";
        }
        return null;
    }

    private static boolean isEmpty(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.findAny().isEmpty();
        }
    }

    /** True when {@code target} holds a {@code SKILL.md} whose front matter names this skill. */
    static boolean isOurs(Path target) {
        Path file = target.resolve("SKILL.md");
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String first = reader.readLine();
            if (first == null || !first.strip().equals("---")) {
                return false;
            }
            String line;
            for (int i = 0; i < 50 && (line = reader.readLine()) != null; i++) {
                String text = line.strip();
                if (text.equals("---")) {
                    return false;
                }
                if (text.equals("name: " + SKILL)) {
                    return true;
                }
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return false;   // unreadable or not text: not ours
        }
    }

    /** The '/'-separated relative paths of the bundled skill files, {@code SKILL.md} included. */
    static List<String> index() throws IOException {
        List<String> files = new ArrayList<>();
        try (InputStream in = SkillCommand.class.getResourceAsStream(RESOURCES + "index.txt")) {
            if (in == null) {
                throw new IOException("this build of App Logger does not include the agent skill");
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                String name = line.strip();
                if (name.isEmpty()) {
                    continue;
                }
                if (name.startsWith("/") || name.contains("\\") || name.contains(":")
                        || List.of(name.split("/")).contains("..")) {
                    throw new IOException("unexpected skill file name: " + name);
                }
                files.add(name);
            }
        }
        if (!files.contains("SKILL.md")) {
            throw new IOException("the bundled agent skill has no SKILL.md");
        }
        return files;
    }

    /** The bytes of bundled skill file {@code relative}. */
    static byte[] read(String relative) throws IOException {
        try (InputStream in = SkillCommand.class.getResourceAsStream(RESOURCES + SKILL + "/" + relative)) {
            if (in == null) {
                throw new IOException("this build of App Logger does not include the agent skill file "
                        + relative);
            }
            return in.readAllBytes();
        }
    }
}
