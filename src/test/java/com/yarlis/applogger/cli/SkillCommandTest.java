/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** {@code applogger skill}: the bundled agent skill and where it gets installed. */
public class SkillCommandTest {

    private final Path home = Temp.dir();
    private final Path project = Temp.dir();

    private MainTest.Run skill(String... args) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code;
        try {
            code = SkillCommand.run(Arrays.asList(args), new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8), home, project);
        } catch (UsageException e) {
            return new MainTest.Run(Main.USAGE, out.toString(StandardCharsets.UTF_8), e.getMessage());
        }
        return new MainTest.Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static List<String> filesBelow(Path dir) throws IOException {
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return names;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile)
                    .forEach(p -> names.add(dir.relativize(p).toString().replace('\\', '/')));
        }
        names.sort(null);
        return names;
    }

    private void assertInstalled(Path skillsDir) throws IOException {
        Path target = skillsDir.resolve("app-logger");
        List<String> expected = new ArrayList<>(SkillCommand.index());
        expected.sort(null);
        Assert.eq(expected, filesBelow(target), "files in " + target);
        for (String file : expected) {
            Assert.isTrue(Arrays.equals(SkillCommand.read(file), Files.readAllBytes(target.resolve(file))),
                    file + " is the bundled file, byte for byte");
        }
    }

    // ------------------------------------------------------------------ the skill itself

    /** The bundled skill must be valid under the Agent Skills specification (agentskills.io). */
    @Test
    public void bundledSkillFollowsTheAgentSkillsSpecification() throws Exception {
        List<String> index = SkillCommand.index();
        Assert.isTrue(index.contains("SKILL.md"), "index: " + index);
        String text = new String(SkillCommand.read("SKILL.md"), StandardCharsets.UTF_8).replace("\r\n", "\n");
        Assert.isTrue(text.startsWith("---\n"), "SKILL.md starts with YAML front matter");
        int end = text.indexOf("\n---\n", 4);
        Assert.isTrue(end > 0, "front matter is closed");
        String frontMatter = text.substring(4, end + 1);
        String body = text.substring(end + 5);

        Matcher name = Pattern.compile("(?m)^name: (.+)$").matcher(frontMatter);
        Assert.isTrue(name.find(), "name field");
        Assert.eq(SkillCommand.SKILL, name.group(1).trim(), "name equals the folder name");
        Assert.isTrue(name.group(1).trim().matches("[a-z0-9]+(-[a-z0-9]+)*") && name.group(1).trim().length() <= 64,
                "name: lowercase letters, digits and single hyphens, at most 64 characters");

        Matcher description = Pattern.compile("(?m)^description: (.+)$").matcher(frontMatter);
        Assert.isTrue(description.find(), "description field");
        int length = description.group(1).trim().length();
        Assert.isTrue(length >= 40 && length <= 1024, "description is 1-1024 characters, was " + length);
        Assert.contains(description.group(1), "Use when");

        Matcher compatibility = Pattern.compile("(?m)^compatibility: (.+)$").matcher(frontMatter);
        if (compatibility.find()) {
            Assert.isTrue(compatibility.group(1).trim().length() <= 500, "compatibility is at most 500 characters");
        }
        Assert.isTrue(body.split("\n").length < 500, "SKILL.md stays under 500 lines");

        // Every file the skill points to is shipped, one level deep, and nothing is left unreferenced.
        Matcher link = Pattern.compile("\\]\\((references/[A-Za-z0-9._-]+)\\)").matcher(body);
        List<String> linked = new ArrayList<>();
        while (link.find()) {
            Assert.isTrue(index.contains(link.group(1)), "linked file is bundled: " + link.group(1));
            linked.add(link.group(1));
        }
        for (String file : index) {
            Assert.isTrue(file.equals("SKILL.md") || linked.contains(file), "SKILL.md links to " + file);
            Assert.isTrue(file.split("/").length <= 2, "one level deep: " + file);
            Assert.isTrue(SkillCommand.read(file).length > 0, file + " is not empty");
        }
    }

    /** What the skill tells an agent to type must exist in this CLI. */
    @Test
    public void commandsNamedInTheSkillExist() throws Exception {
        StringBuilder all = new StringBuilder();
        for (String file : SkillCommand.index()) {
            all.append(new String(SkillCommand.read(file), StandardCharsets.UTF_8)).append('\n');
        }
        Matcher command = Pattern.compile("(?m)^\\s*applogger ([a-z]+)\\b").matcher(all);
        int seen = 0;
        while (command.find()) {
            String word = command.group(1);
            Assert.isTrue(word.equals("service") || Help.forCommand(word) != null,
                    "the skill mentions 'applogger " + word + "', which is not a command");
            seen++;
        }
        Assert.isTrue(seen >= 10, "found the command examples, saw " + seen);
        MainTest.Run shown = skill("show");
        Assert.eq(0, shown.code());
        Assert.isTrue(shown.out().startsWith("---"), "show prints SKILL.md");
        Assert.contains(shown.out(), "name: app-logger");
    }

    // ------------------------------------------------------------------ install

    @Test
    public void autoInstallsForTheAgentsFoundInTheHomeDirectory() throws Exception {
        Files.createDirectories(home.resolve(".claude"));
        Files.createDirectories(home.resolve(".cursor"));
        Files.createDirectories(home.resolve(".codex"));
        MainTest.Run r = skill("install");
        Assert.eq(0, r.code(), r.err());
        assertInstalled(home.resolve(".claude/skills"));
        assertInstalled(home.resolve(".agents/skills"));
        Assert.isFalse(Files.exists(home.resolve(".cursor/skills")), "Cursor is served by the shared directory");
        Assert.isFalse(Files.exists(home.resolve(".codex/skills")), "Codex reads the shared directory");
        Assert.contains(r.out(), "Claude Code");
        Assert.contains(r.out(), "OpenAI Codex, Cursor");
        Assert.notContains(r.out(), "No coding agent was found");
        Assert.eq(List.of(), filesBelow(project), "user scope never writes into the project");
    }

    @Test
    public void autoWithoutAnyAgentUsesTheSharedDirectory() throws Exception {
        MainTest.Run r = skill("install");
        Assert.eq(0, r.code(), r.err());
        assertInstalled(home.resolve(".agents/skills"));
        Assert.isFalse(Files.exists(home.resolve(".claude")), "nothing else is created");
        Assert.contains(r.out(), "No coding agent was found");
        Assert.contains(r.out(), "--agent claude, codex, cursor, gemini, copilot, agents");
    }

    @Test
    public void namedAgentsAndProjectScope() throws Exception {
        MainTest.Run r = skill("install", "--agent", "copilot,Gemini", "--agent=claude", "--scope", "project");
        Assert.eq(0, r.code(), r.err());
        assertInstalled(project.resolve(".github/skills"));
        assertInstalled(project.resolve(".gemini/skills"));
        assertInstalled(project.resolve(".claude/skills"));
        Assert.eq(List.of(), filesBelow(home), "project scope never writes into the home directory");

        MainTest.Run user = skill("install", "--agent", "copilot");
        Assert.eq(0, user.code(), user.err());
        assertInstalled(home.resolve(".copilot/skills"));
    }

    @Test
    public void allCoversEveryDirectoryOnce() throws Exception {
        MainTest.Run r = skill("install", "--agent", "all");
        Assert.eq(0, r.code(), r.err());
        for (String dir : List.of(".claude/skills", ".agents/skills", ".cursor/skills", ".gemini/skills",
                ".copilot/skills")) {
            assertInstalled(home.resolve(dir));
        }
        long listed = r.out().lines().filter(line -> line.matches(".*skills[/\\\\]app-logger.*")).count();
        Assert.eq(5, listed, "five directories, the shared one listed once: " + r.out());
    }

    @Test
    public void customDirectory() throws Exception {
        Path custom = project.resolve("my agent").resolve("skills");
        MainTest.Run r = skill("install", "--dir", custom.toString());
        Assert.eq(0, r.code(), r.err());
        assertInstalled(custom);

        MainTest.Run relative = skill("install", "--dir", "rel/skills");
        Assert.eq(0, relative.code(), relative.err());
        assertInstalled(project.resolve("rel/skills"));

        MainTest.Run tilde = skill("install", "--dir", "~/elsewhere");
        Assert.eq(0, tilde.code(), tilde.err());
        assertInstalled(home.resolve("elsewhere"));
    }

    @Test
    public void dryRunChangesNothing() throws Exception {
        Files.createDirectories(home.resolve(".claude"));
        MainTest.Run r = skill("install", "--dry-run");
        Assert.eq(0, r.code(), r.err());
        Assert.contains(r.out(), "Would install");
        Assert.contains(r.out(), home.resolve(".claude/skills/app-logger").toString());
        Assert.isFalse(Files.exists(home.resolve(".claude/skills")), "nothing written");

        skill("install");
        MainTest.Run remove = skill("uninstall", "--dry-run");
        Assert.eq(0, remove.code(), remove.err());
        Assert.contains(remove.out(), "Would remove");
        assertInstalled(home.resolve(".claude/skills"));
    }

    @Test
    public void installingAgainUpdatesAnExistingCopy() throws Exception {
        Path target = home.resolve(".agents/skills/app-logger");
        Assert.eq(0, skill("install").code());
        Files.writeString(target.resolve("SKILL.md"), "---\nname: app-logger\ndescription: an older copy\n---\nold\n");
        Files.delete(target.resolve("references/http-api.md"));
        MainTest.Run r = skill("install");
        Assert.eq(0, r.code(), r.err());
        assertInstalled(home.resolve(".agents/skills"));
    }

    @Test
    public void refusesAFolderThatIsNotTheSkillUnlessForced() throws Exception {
        Path target = home.resolve(".agents/skills/app-logger");
        Temp.file(target, "notes.txt", "mine\n");
        MainTest.Run r = skill("install");
        Assert.eq(1, r.code());
        Assert.contains(r.err(), "is not the App Logger skill; use --force");
        Assert.eq(List.of("notes.txt"), filesBelow(target), "nothing written");

        // someone else's skill with the same folder name is not ours either
        Temp.file(target, "SKILL.md", "---\nname: other-skill\ndescription: x\n---\n");
        Assert.eq(1, skill("install").code());
        Assert.isFalse(SkillCommand.isOurs(target), "a different name in the front matter");

        MainTest.Run forced = skill("install", "--force");
        Assert.eq(0, forced.code(), forced.err());
        Assert.eq("mine\n", Files.readString(target.resolve("notes.txt")), "the user's file is kept");
        Assert.isTrue(SkillCommand.isOurs(target), "now it is the skill");

        // an empty folder, or a plain file in the way
        Files.createDirectories(home.resolve(".claude/skills/app-logger"));
        Assert.eq(0, skill("install", "--agent", "claude").code(), "an empty folder is fine");
        Temp.file(home.resolve(".gemini/skills"), "app-logger", "a file, not a folder");
        MainTest.Run file = skill("install", "--agent", "gemini", "--force");
        Assert.eq(1, file.code());
        Assert.contains(file.err(), "exists and is not a directory");
    }

    /** One refused directory must not leave the others half installed. */
    @Test
    public void aRefusalWritesNothingAnywhere() throws Exception {
        Temp.file(home.resolve(".gemini/skills/app-logger"), "notes.txt", "mine\n");
        MainTest.Run r = skill("install", "--agent", "claude,gemini");
        Assert.eq(1, r.code());
        Assert.isFalse(Files.exists(home.resolve(".claude/skills")), "claude was listed first but nothing was written");
    }

    @Test
    public void refusesToWriteThroughASymbolicLink() throws Exception {
        Path target = home.resolve(".agents/skills/app-logger");
        Assert.eq(0, skill("install").code());
        Path victim = Temp.file(home, "victim.txt", "keep me\n");
        Files.delete(target.resolve("SKILL.md"));
        try {
            Files.createSymbolicLink(target.resolve("SKILL.md"), victim);
        } catch (IOException | UnsupportedOperationException e) {
            Assume.skip("symbolic links are not available here: " + e);
        }
        MainTest.Run r = skill("install", "--force");
        Assert.eq(1, r.code());
        Assert.contains(r.err(), "refusing to write through a symbolic link");
        Assert.eq("keep me\n", Files.readString(victim));
    }

    /** A linked folder inside the skill must not let install or uninstall reach outside it. */
    @Test
    public void neverReachesThroughALinkedFolderInsideTheSkill() throws Exception {
        Path target = home.resolve(".agents/skills/app-logger");
        Assert.eq(0, skill("install").code());
        Path notes = Files.createDirectories(home.resolve("my notes"));
        Path precious = Temp.file(notes, "configuration.md", "my own notes\n");
        for (String name : SkillCommand.index()) {
            if (name.startsWith("references/")) {
                Files.delete(target.resolve(name));
            }
        }
        Files.delete(target.resolve("references"));
        try {
            Files.createSymbolicLink(target.resolve("references"), notes);
        } catch (IOException | UnsupportedOperationException e) {
            Assume.skip("symbolic links are not available here: " + e);
        }

        MainTest.Run install = skill("install");
        Assert.eq(1, install.code());
        Assert.contains(install.err(), "refusing to write through a symbolic link: " + target.resolve("references"));
        Assert.eq("my own notes\n", Files.readString(precious), "install did not write through the link");

        MainTest.Run uninstall = skill("uninstall");
        Assert.eq(1, uninstall.code());
        Assert.contains(uninstall.err(), "is a symbolic link");
        Assert.eq("my own notes\n", Files.readString(precious), "uninstall did not delete through the link");
        Assert.isTrue(Files.exists(target.resolve("SKILL.md")), "left untouched");
    }

    /** On Windows, a directory junction is not a symbolic link to Files.isSymbolicLink but still redirects I/O. */
    @Test
    public void neverReachesThroughAWindowsJunctionInsideTheSkill() throws Exception {
        if (!Platform.isWindows()) {
            Assume.skip("Windows junctions only exist on Windows");
        }
        Path target = home.resolve(".agents/skills/app-logger");
        Assert.eq(0, skill("install").code());
        Path notes = Files.createDirectories(home.resolve("my notes"));
        Path precious = Temp.file(notes, "configuration.md", "my own notes\n");
        for (String name : SkillCommand.index()) {
            if (name.startsWith("references/")) {
                Files.delete(target.resolve(name));
            }
        }
        Files.delete(target.resolve("references"));
        Process mklink = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J",
                target.resolve("references").toString(), notes.toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        if (mklink.waitFor() != 0) {
            Assume.skip("mklink /J failed with exit code " + mklink.exitValue());
        }

        MainTest.Run install = skill("install");
        Assert.eq(1, install.code());
        Assert.contains(install.err(), "refusing to write through a symbolic link: " + target.resolve("references"));
        Assert.eq("my own notes\n", Files.readString(precious), "install did not write through the junction");

        MainTest.Run uninstall = skill("uninstall");
        Assert.eq(1, uninstall.code());
        Assert.contains(uninstall.err(), "is a symbolic link");
        Assert.eq("my own notes\n", Files.readString(precious), "uninstall did not delete through the junction");
        Assert.isTrue(Files.exists(target.resolve("SKILL.md")), "left untouched");
    }

    /** The skill folder itself may be a link to a shared copy (other tools set it up that way). */
    @Test
    public void aLinkedSkillFolderIsFollowed() throws Exception {
        Assert.eq(0, skill("install", "--agent", "agents").code());
        Path shared = home.resolve(".agents/skills/app-logger");
        Files.createDirectories(home.resolve(".claude/skills"));
        try {
            Files.createSymbolicLink(home.resolve(".claude/skills/app-logger"), shared);
        } catch (IOException | UnsupportedOperationException e) {
            Assume.skip("symbolic links are not available here: " + e);
        }
        Files.writeString(shared.resolve("SKILL.md"), "---\nname: app-logger\ndescription: older\n---\n");
        MainTest.Run r = skill("install", "--agent", "claude");
        Assert.eq(0, r.code(), r.err());
        assertInstalled(home.resolve(".agents/skills"));
    }

    /** A target that cannot be written is found before the first file goes anywhere. */
    @Test
    public void anUnwritableTargetIsFoundBeforeAnythingIsWritten() throws Exception {
        Temp.file(home, ".gemini", "a file where the agent's folder would be\n");
        MainTest.Run r = skill("install", "--agent", "claude,gemini");
        Assert.eq(1, r.code());
        Assert.contains(r.err(), "cannot write the skill to " + home.resolve(".gemini/skills/app-logger"));
        Assert.contains(r.err(), "is not a directory");
        Assert.isFalse(Files.exists(home.resolve(".claude")), "claude was listed first but nothing was written");
        Assert.notContains(r.out(), "Installed");
    }

    /** SKILL.md marks the folder as ours, so it is the last file uninstall removes. */
    @Test
    public void uninstallCanBeRunAgainAfterItStoppedHalfway() throws Exception {
        Path target = home.resolve(".agents/skills/app-logger");
        Assert.eq(0, skill("install").code());
        // as if an earlier uninstall had removed the references and then stopped
        for (String name : SkillCommand.index()) {
            if (!name.equals("SKILL.md")) {
                Files.delete(target.resolve(name));
            }
        }
        Assert.isTrue(SkillCommand.isOurs(target), "still recognised");
        MainTest.Run r = skill("uninstall");
        Assert.eq(0, r.code(), r.err());
        Assert.isFalse(Files.exists(target), "removed completely");
    }

    @Test
    public void homeDirectoryFollowsTheHomeVariableOutsideWindows() {
        Path fromVariable = Path.of(home.toString());
        Assert.eq(fromVariable.normalize(), SkillCommand.homeDirectory(home.toString(), project.toString(), false));
        Assert.eq(project.toAbsolutePath().normalize(), SkillCommand.homeDirectory(home.toString(), project.toString(), true),
                "Windows uses the profile directory Java reports");
        Assert.eq(project.toAbsolutePath().normalize(), SkillCommand.homeDirectory(null, project.toString(), false));
        Assert.eq(project.toAbsolutePath().normalize(), SkillCommand.homeDirectory("  ", project.toString(), false));
        Assert.eq(project.toAbsolutePath().normalize(), SkillCommand.homeDirectory("relative/home", project.toString(), false),
                "a relative HOME is not usable");
    }

    // ------------------------------------------------------------------ uninstall and list

    @Test
    public void uninstallRemovesOnlyTheFilesItInstalled() throws Exception {
        Files.createDirectories(home.resolve(".claude"));
        Assert.eq(0, skill("install", "--agent", "claude,agents").code());
        Path kept = Temp.file(home.resolve(".agents/skills/app-logger"), "my-notes.md", "mine\n");

        MainTest.Run r = skill("uninstall", "--agent", "claude,agents,gemini");
        Assert.eq(0, r.code(), r.err());
        Assert.isFalse(Files.exists(home.resolve(".claude/skills/app-logger")), "removed completely");
        Assert.isTrue(Files.isDirectory(home.resolve(".claude/skills")), "the skills directory itself stays");
        Assert.eq(List.of("my-notes.md"), filesBelow(kept.getParent()), "the user's file stays");
        Assert.contains(r.out(), "other files in it were kept");
        Assert.contains(r.out(), "Not installed: " + home.resolve(".gemini/skills/app-logger"));

        // a folder of the same name that is someone else's is never touched
        Path foreign = home.resolve(".cursor/skills/app-logger");
        Temp.file(foreign, "SKILL.md", "---\nname: something-else\ndescription: x\n---\n");
        MainTest.Run other = skill("uninstall", "--agent", "cursor");
        Assert.eq(1, other.code());
        Assert.contains(other.err(), "is not the App Logger skill; left untouched");
        Assert.isTrue(Files.exists(foreign.resolve("SKILL.md")), "left untouched");
    }

    @Test
    public void listShowsWhatWasFoundAndInstalled() throws Exception {
        Files.createDirectories(home.resolve(".gemini"));
        MainTest.Run before = skill("list");
        Assert.eq(0, before.code(), before.err());
        Assert.isTrue(Pattern.compile("(?m)^\\s+gemini\\s+Gemini CLI\\s+yes\\s+no\\s").matcher(before.out()).find(),
                before.out());
        Assert.isTrue(Pattern.compile("(?m)^\\s+claude\\s+Claude Code\\s+no\\s+no\\s").matcher(before.out()).find(),
                before.out());
        Assert.contains(before.out(), home.resolve(".copilot/skills").toString());
        Assert.contains(before.out(), "copilot .github/skills");

        Assert.eq(0, skill("install").code());
        MainTest.Run after = skill("list");
        Assert.isTrue(Pattern.compile("(?m)^\\s+gemini\\s+Gemini CLI\\s+yes\\s+yes\\s").matcher(after.out()).find(),
                "installed through the shared directory: " + after.out());
        Assert.isTrue(Pattern.compile("(?m)^\\s+claude\\s+Claude Code\\s+no\\s+no\\s").matcher(after.out()).find(),
                "Claude Code does not read the shared directory: " + after.out());
    }

    // ------------------------------------------------------------------ usage

    @Test
    public void usageErrors() throws Exception {
        Assert.contains(skill().err(), "needs a command: list, install, uninstall or show");
        Assert.contains(skill("frobnicate").err(), "unknown skill command 'frobnicate'");
        Assert.contains(skill("install", "--agent", "emacs").err(), "unknown agent 'emacs'");
        Assert.contains(skill("install", "--scope", "galaxy").err(), "--scope must be user or project");
        Assert.contains(skill("install", "--dir", "x", "--agent", "claude").err(), "--dir cannot be combined");
        Assert.contains(skill("install", "extra").err(), "unexpected argument 'extra'");
        Assert.contains(skill("list", "--agent", "claude").err(), "'skill list' does not take --agent");
        Assert.contains(skill("uninstall", "--force").err(), "'skill uninstall' does not take --force");
        Assert.eq(List.of(), filesBelow(home), "usage errors write nothing");

        // through the real entry point: exit code 2, and the command has help
        MainTest.Run main = MainTest.run("skill", "install", "--agent", "emacs");
        Assert.eq(2, main.code());
        Assert.contains(main.err(), "unknown agent 'emacs'");
        MainTest.Run help = MainTest.run("skill", "--help");
        Assert.eq(0, help.code());
        Assert.contains(help.out(), "Usage: applogger skill list");
        Assert.contains(MainTest.run("help").out(), "skill    <list|install|uninstall|show>");
    }
}
