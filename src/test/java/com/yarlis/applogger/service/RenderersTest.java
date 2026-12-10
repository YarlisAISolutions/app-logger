/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

public class RenderersTest {

    private static final List<String> JVM = List.of("-XX:+UseSerialGC", "-Xms16m", "-Xmx256m", "-Dfile.encoding=UTF-8");

    /** A non-ASCII letter when file names can hold one here (not under the POSIX/C locale), else 'e'. */
    static final String E_ACUTE = pathCharsetCanEncode('\u00E9') ? "\u00E9" : "e";

    static boolean pathCharsetCanEncode(char c) {
        try {
            return java.nio.charset.Charset.forName(System.getProperty("sun.jnu.encoding", "UTF-8"))
                    .newEncoder().canEncode(c);
        } catch (RuntimeException e) {
            return false;
        }
    }

    static ServiceSpec unix(Scope scope, String name, String config, String log) {
        return new ServiceSpec(name, scope, Path.of("/opt/app logger/runtime/bin/java"),
                Path.of("/opt/app logger/runtime/bin/java"), JVM, Path.of("/opt/app logger/lib/applogger.jar"),
                Path.of(config), log == null ? null : Path.of(log), Path.of(config).getParent(),
                ServiceSpec.describeName(name));
    }

    static ServiceSpec windows(Scope scope, String name, String config, String log) {
        return new ServiceSpec(name, scope, Path.of("C:\\Program Files\\App Logger\\runtime\\bin\\java.exe"),
                Path.of("C:\\Program Files\\App Logger\\runtime\\bin\\javaw.exe"), JVM,
                Path.of("C:\\Program Files\\App Logger\\lib\\applogger.jar"), Path.of(config), Path.of(log),
                Path.of("C:\\Users\\siri\\My Logs"), ServiceSpec.describeName(name));
    }

    // ------------------------------------------------------------------ systemd

    @Test
    public void systemdUserUnitGolden() {
        String unit = SystemdUnit.render(unix(Scope.USER, "applogger", "/home/siri/my config/applogger.conf", null));
        String expected = String.join("\n",
                "# App Logger service, written by 'applogger service install'.",
                "# Remove it with 'applogger service uninstall'.",
                "",
                "[Unit]",
                "Description=App Logger - tails application logs and serves them over HTTP",
                "Documentation=https://github.com/YarlisAISolutions/app-logger",
                "After=network.target",
                "",
                "[Service]",
                "Type=simple",
                "ExecStart=\"/opt/app logger/runtime/bin/java\" -XX:+UseSerialGC -Xms16m -Xmx256m"
                        + " -Dfile.encoding=UTF-8 -jar \"/opt/app logger/lib/applogger.jar\" run"
                        + " --config \"/home/siri/my config/applogger.conf\"",
                "WorkingDirectory=/home/siri/my config",
                "Restart=on-failure",
                "RestartSec=5",
                "SuccessExitStatus=143",
                "NoNewPrivileges=true",
                "",
                "[Install]",
                "WantedBy=default.target",
                "");
        Assert.eq(expected, unit);
    }

    @Test
    public void systemdUserScopeOmitsProtectSystem() {
        String unit = SystemdUnit.render(unix(Scope.USER, "applogger", "/etc/a.conf", null));
        Assert.notContains(unit, "ProtectSystem");
        Assert.contains(unit, "\nNoNewPrivileges=true\n");
        Assert.contains(unit, "\nRestart=on-failure\n");
        Assert.contains(unit, "\nRestartSec=5\n");
        Assert.contains(unit, "\nSuccessExitStatus=143\n");
        Assert.contains(unit, "\nType=simple\n");
        Assert.contains(unit, "\nWantedBy=default.target\n");
    }

    @Test
    public void systemdSystemScopeHasProtectSystem() {
        String unit = SystemdUnit.render(unix(Scope.SYSTEM, "e2e", "/etc/applogger/applogger.conf", null));
        Assert.contains(unit, "\nProtectSystem=full\n");
        Assert.contains(unit, "\nNoNewPrivileges=true\n");
        Assert.contains(unit, "\nWantedBy=multi-user.target\n");
        Assert.contains(unit, "Description=App Logger - tails application logs and serves them over HTTP (e2e)\n");
        Assert.contains(unit, "uninstall --scope system --name e2e'");
        Assert.notContains(unit, "default.target");
    }

    @Test
    public void systemdQuoting() {
        Assert.eq("plain", SystemdUnit.quote("plain"));
        Assert.eq("\"a b\"", SystemdUnit.quote("a b"));
        Assert.eq("\"\"", SystemdUnit.quote(""));
        Assert.eq("50%%", SystemdUnit.quote("50%"));
        Assert.eq("$$HOME", SystemdUnit.quote("$HOME"));
        Assert.eq("\"a\\\"b\"", SystemdUnit.quote("a\"b"));
        Assert.eq("\"a\\\\b\"", SystemdUnit.quote("a\\b"));
        Assert.eq("\"x;y\"", SystemdUnit.quote("x;y"));
        Assert.eq("\"it's\"", SystemdUnit.quote("it's"));
        Assert.eq("a&b<c>", SystemdUnit.quote("a&b<c>"));
        Assert.eq("\u65E5\u672C\u8A9E-\u00E9", SystemdUnit.quote("\u65E5\u672C\u8A9E-\u00E9"));
        Assert.eq("\"a\tb\"", SystemdUnit.quote("a\tb"));
        Assert.eq("\"100%% $$x \\\"q\\\"\"", SystemdUnit.quote("100% $x \"q\""));
    }

    @Test
    public void systemdExecStartWithSpecialPaths() {
        Assume.that(java.io.File.separatorChar == '/', "Windows paths cannot contain \" < >");
        String unit = SystemdUnit.render(unix(Scope.SYSTEM, "applogger",
                "/srv/my logs/100% $real \"q\" & <x> " + E_ACUTE + ".conf", null));
        Assert.contains(unit, "--config \"/srv/my logs/100%% $$real \\\"q\\\" & <x> " + E_ACUTE + ".conf\"\n");
        Assert.contains(unit, "WorkingDirectory=/srv/my logs\n");
        Path percentDir = Path.of("/srv/100% dir/a.conf");
        String unit2 = SystemdUnit.render(unix(Scope.USER, "applogger", percentDir.toString(), null));
        Assert.contains(unit2, "WorkingDirectory=/srv/100%% dir\n");
    }

    // ------------------------------------------------------------------ launchd

    @Test
    public void launchdPlistGolden() {
        String plist = LaunchdPlist.render(unix(Scope.USER, "applogger", "/Users/siri/cfg/applogger.conf",
                "/Users/siri/Library/Logs/AppLogger/applogger.log"));
        String expected = String.join("\n",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
                "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">",
                "<plist version=\"1.0\">",
                "<dict>",
                "  <key>Label</key>",
                "  <string>com.yarlis.applogger</string>",
                "  <key>ProgramArguments</key>",
                "  <array>",
                "    <string>/opt/app logger/runtime/bin/java</string>",
                "    <string>-XX:+UseSerialGC</string>",
                "    <string>-Xms16m</string>",
                "    <string>-Xmx256m</string>",
                "    <string>-Dfile.encoding=UTF-8</string>",
                "    <string>-jar</string>",
                "    <string>/opt/app logger/lib/applogger.jar</string>",
                "    <string>run</string>",
                "    <string>--config</string>",
                "    <string>/Users/siri/cfg/applogger.conf</string>",
                "  </array>",
                "  <key>RunAtLoad</key>",
                "  <true/>",
                "  <key>KeepAlive</key>",
                "  <true/>",
                "  <key>ProcessType</key>",
                "  <string>Background</string>",
                "  <key>ThrottleInterval</key>",
                "  <integer>10</integer>",
                "  <key>WorkingDirectory</key>",
                "  <string>/Users/siri/cfg</string>",
                "  <key>StandardOutPath</key>",
                "  <string>/Users/siri/Library/Logs/AppLogger/applogger.log</string>",
                "  <key>StandardErrorPath</key>",
                "  <string>/Users/siri/Library/Logs/AppLogger/applogger.log</string>",
                "</dict>",
                "</plist>",
                "");
        Assert.eq(expected, plist);
    }

    @Test
    public void launchdEscapesEveryValue() {
        Assume.that(java.io.File.separatorChar == '/', "Windows paths cannot contain \" < >");
        String plist = LaunchdPlist.render(unix(Scope.SYSTEM, "e2e", "/Users/o'brien/a&b <c> \"d\" 100% $x " + E_ACUTE + ".conf",
                "/Library/Logs/AppLogger/e2e.log"));
        Assert.contains(plist, "<string>com.yarlis.applogger.e2e</string>");
        Assert.contains(plist, "<string>/Users/o&apos;brien/a&amp;b &lt;c&gt; &quot;d&quot; 100% $x " + E_ACUTE + ".conf</string>");
        Assert.contains(plist, "<string>/Users/o&apos;brien</string>");
        Assert.notContains(plist, "--log-file");
        Assert.notContains(plist, "a&b");
    }

    // ------------------------------------------------------------------ Windows task

    @Test
    public void taskXmlUserScope() {
        ServiceSpec spec = windows(Scope.USER, "applogger", "C:\\Users\\siri\\My Logs\\app & co.conf",
                "C:\\Users\\siri\\AppData\\Local\\AppLogger\\logs\\applogger.log");
        String xml = WindowsTaskXml.render(spec, "corp\\o'brien");
        Assert.isTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n<Task version=\"1.2\""), xml);
        Assert.contains(xml, "<URI>\\AppLogger\\applogger</URI>");
        Assert.contains(xml, "<LogonTrigger>\n      <Enabled>true</Enabled>\n      <UserId>corp\\o&apos;brien</UserId>");
        Assert.contains(xml, "<LogonType>InteractiveToken</LogonType>");
        Assert.contains(xml, "<RunLevel>LeastPrivilege</RunLevel>");
        Assert.notContains(xml, "BootTrigger");
        Assert.notContains(xml, "S-1-5-18");
        Assert.contains(xml, "<Command>C:\\Program Files\\App Logger\\runtime\\bin\\javaw.exe</Command>");
        Assert.contains(xml, "<Arguments>-XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 -jar"
                + " &quot;C:\\Program Files\\App Logger\\lib\\applogger.jar&quot; run --config"
                + " &quot;C:\\Users\\siri\\My Logs\\app &amp; co.conf&quot; --log-file"
                + " &quot;C:\\Users\\siri\\AppData\\Local\\AppLogger\\logs\\applogger.log&quot;</Arguments>");
        Assert.contains(xml, "<WorkingDirectory>C:\\Users\\siri\\My Logs</WorkingDirectory>");
        for (String setting : List.of("<MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>",
                "<DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>",
                "<StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>",
                "<StartWhenAvailable>true</StartWhenAvailable>",
                "<ExecutionTimeLimit>PT0S</ExecutionTimeLimit>",
                "<RestartOnFailure>\n      <Interval>PT1M</Interval>\n      <Count>999</Count>\n    </RestartOnFailure>",
                "<Enabled>true</Enabled>")) {
            Assert.contains(xml, setting);
        }
    }

    @Test
    public void taskXmlSystemScope() {
        ServiceSpec spec = windows(Scope.SYSTEM, "e2e", "C:\\ProgramData\\AppLogger\\applogger.conf",
                "C:\\ProgramData\\AppLogger\\logs\\e2e.log");
        String xml = WindowsTaskXml.render(spec, null);
        Assert.contains(xml, "<BootTrigger>");
        Assert.contains(xml, "<UserId>S-1-5-18</UserId>");
        Assert.contains(xml, "<RunLevel>HighestAvailable</RunLevel>");
        Assert.notContains(xml, "LogonTrigger");
        Assert.notContains(xml, "InteractiveToken");
        Assert.contains(xml, "<Command>C:\\Program Files\\App Logger\\runtime\\bin\\java.exe</Command>");
        Assert.contains(xml, "<URI>\\AppLogger\\e2e</URI>");
        Assert.contains(xml, "(e2e)</Description>");
    }

    @Test
    public void taskXmlEncodingIsUtf16LeWithBom() {
        byte[] bytes = WindowsTaskXml.encode("<a>\u00E9\n</a>\n");
        Assert.eq(0xFF, bytes[0] & 0xFF);
        Assert.eq(0xFE, bytes[1] & 0xFF);
        String text = new String(Arrays.copyOfRange(bytes, 2, bytes.length), StandardCharsets.UTF_16LE);
        Assert.eq("<a>\u00E9\r\n</a>\r\n", text);
    }

    @Test
    public void windowsCommandLineQuoting() {
        Assert.eq("plain", Text.win("plain", false));
        Assert.eq("\"plain\"", Text.win("plain", true));
        Assert.eq("\"a b\"", Text.win("a b", false));
        Assert.eq("\"\"", Text.win("", false));
        Assert.eq("\"C:\\a b\\\\\"", Text.win("C:\\a b\\", false));
        Assert.eq("\"a\\\"b\"", Text.win("a\"b", false));
        Assert.eq("\"a\\\\\\\"b\"", Text.win("a\\\"b", false));
        Assert.eq("\"C:\\x\\y.jar\"", Text.win("C:\\x\\y.jar", true));
        Assert.eq("C:\\a\\b", Text.windowsPath(Path.of("C:\\a\\b")));
    }

    // ------------------------------------------------------------------ PowerShell + native service

    @Test
    public void powerShellQuotingAndEncoding() {
        Assert.eq("'it''s'", PowerShell.quote("it's"));
        Assert.eq("'a\u2019\u2019b\u2018\u2018c'", PowerShell.quote("a\u2019b\u2018c"));
        Assert.eq("'$env:X `n \"q\"'", PowerShell.quote("$env:X `n \"q\""));
        Assert.eq("ZABpAHIA", PowerShell.encode("dir"));
        String script = "Write-Output '\u00E9 \u00FC \u65E5\u672C O''Brien'\n";
        Assert.eq(script, PowerShell.decode(PowerShell.encode(script)));
        List<String> command = PowerShell.command(script);
        Assert.eq(List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-EncodedCommand"), command.subList(0, 6));
        Assert.eq(script, PowerShell.scriptOf(command));
        Assert.isNull(PowerShell.scriptOf(List.of("schtasks", "/Run")), "not PowerShell");
    }

    @Test
    public void nativeServiceBinaryPath() {
        ServiceSpec spec = windows(Scope.SYSTEM, "e2e", "C:\\Data\\O'Brien & Co\\applogger.conf",
                "C:\\ProgramData\\AppLogger\\logs\\e2e.log");
        Assert.eq("\"C:\\Program Files\\App Logger\\runtime\\bin\\java.exe\" --enable-native-access=ALL-UNNAMED"
                + " -XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 -Xrs"
                + " -jar \"C:\\Program Files\\App Logger\\lib\\applogger.jar\" service run-native --name AppLogger-e2e"
                + " --config \"C:\\Data\\O'Brien & Co\\applogger.conf\""
                + " --log-file \"C:\\ProgramData\\AppLogger\\logs\\e2e.log\"", WindowsServiceScript.binaryPath(spec));
    }

    @Test
    public void nativeServiceInstallScript() {
        ServiceSpec spec = windows(Scope.SYSTEM, "applogger", "C:\\Data\\O'Brien\\applogger.conf",
                "C:\\ProgramData\\AppLogger\\logs\\applogger.log");
        String script = WindowsServiceScript.render(spec);
        Assert.isTrue(script.startsWith("$ErrorActionPreference = 'Stop'\n$ProgressPreference = 'SilentlyContinue'\n"),
                script);
        Assert.contains(script, "$name = 'AppLogger'\n");
        Assert.contains(script, "& \"$env:SystemRoot\\System32\\sc.exe\" delete $name");
        Assert.contains(script, "New-Service -Name $name -BinaryPathName '\"C:\\Program Files\\App Logger\\runtime");
        Assert.contains(script, "--config \"C:\\Data\\O''Brien\\applogger.conf\"");
        Assert.contains(script, "-DisplayName 'App Logger' -Description 'App Logger - tails application logs and"
                + " serves them over HTTP' -StartupType Automatic");
        Assert.contains(script, "& \"$env:SystemRoot\\System32\\sc.exe\" failure $name reset= 86400 actions= restart/5000/restart/5000/restart/60000");
        Assert.contains(script, "Start-Service -Name $name");
        Assert.isTrue(script.indexOf("sc.exe\" delete") < script.indexOf("New-Service")
                && script.indexOf("New-Service") < script.indexOf("sc.exe\" failure")
                && script.indexOf("sc.exe\" failure") < script.indexOf("Start-Service -Name $name"), "order");
        Assert.contains(WindowsServiceScript.render(windows(Scope.SYSTEM, "e2e", "C:\\a.conf", "C:\\l.log")),
                "-DisplayName 'App Logger (e2e)'");
        Assert.contains(WindowsServiceScript.status("AppLogger"),
                "(Get-Service -Name 'AppLogger' -ErrorAction SilentlyContinue).Status");
    }

    @Test
    public void nohupRecipe() {
        String recipe = NohupRecipe.render(unix(Scope.USER, "applogger", "/home/x/a b.conf", "/home/x/log/applogger.log"));
        Assert.contains(recipe, "nohup '/opt/app logger/runtime/bin/java' -XX:+UseSerialGC -Xms16m -Xmx256m"
                + " -Dfile.encoding=UTF-8 -jar '/opt/app logger/lib/applogger.jar' run --config '/home/x/a b.conf'"
                + " --log-file /home/x/log/applogger.log >/dev/null 2>&1 &\n");
    }

    @Test
    public void shellQuoting() {
        Assert.eq("abc", Text.sh("abc"));
        Assert.eq("'a b'", Text.sh("a b"));
        Assert.eq("'it'\"'\"'s'", Text.sh("it's"));
        Assert.eq("''", Text.sh(""));
        Assert.eq("'$x'", Text.sh("$x"));
    }

    @Test
    public void xmlEscaping() {
        Assert.eq("&amp;&lt;&gt;&quot;&apos;\u00E9", Text.xml("&<>\"'\u00E9"));
    }

    @Test
    public void specRejectsControlCharacters() {
        Assume.that(java.io.File.separatorChar == '/', "Windows paths cannot contain control characters");
        ServiceSpec spec = unix(Scope.USER, "applogger", "/tmp/a\nb.conf", null);
        ServiceException e = Assert.throwsType(ServiceException.class, spec::validateForDefinition);
        Assert.eq(2, e.exitCode());
        Assert.contains(e.getMessage(), "control character");
    }
}
