package io.github.shmelsiniy.netcatty.android;

final class ShellSyntaxCheck {
    public static void main(String[] args) {
        check(ShellSyntax.quote("/a b").equals("'/a b'"), "quote spaces");
        check(ShellSyntax.quote("/qu'ote").equals("'/qu'\\''ote'"), "quote apostrophe");
        check(ShellSyntax.quote("/$(reboot) `id` ; * ?").equals("'/$(reboot) `id` ; * ?'"), "quote metacharacters");
        for (String bad : new String[] {null, "", "relative", "-x", "/a\nb", "/a\rb", "/a\0b", "/a\uFFFD"}) {
            refused(() -> ShellSyntax.quote(bad), "refused path");
        }
        StringBuilder deep = new StringBuilder();
        while (deep.length() < ShellSyntax.COMMAND_BYTES) deep.append("/abcdefgh");
        refused(() -> ShellSyntax.list(deep.toString(), true), "command length");
        check(ShellSyntax.list("/x", true).contains("stat -c"), "stat listing");
        check(ShellSyntax.list("/x", false).contains("ls -lnd"), "ls listing");
        check(!ShellSyntax.probe("abc").contains("NCabc"), "probe echo cannot fake the token");

        ShellSyntax.Item file = ShellSyntax.parse("E 81e8 4 1700000000 1 2 ./a -> b", true, 0);
        check(file.regular && !file.entry.link && !file.entry.directory && file.entry.name.equals("a -> b")
                && file.entry.permissions == 0750 && file.entry.size == 4 && file.entry.modified == 1700000000000L
                && file.entry.owner == 1 && file.entry.group == 2, "stat file");
        ShellSyntax.Item folder = ShellSyntax.parse("E 41ed 0 1 0 0 ./ lead", true, 0);
        check(folder.entry.directory && !folder.regular && folder.entry.name.equals(" lead"), "stat folder");
        check(ShellSyntax.parse("E a1ff 8 1 0 0 ./broken", true, 0).entry.link, "stat link");
        check(!ShellSyntax.parse("E 11a4 0 1 0 0 ./pipe", true, 0).regular, "stat fifo");
        for (String bad : new String[] {"", "Z 0", "E zz 1 1 0 0 ./x", "E 81a4 1 1 0 ./x", "stat: error"}) {
            check(ShellSyntax.parse(bad, true, 0) == null, "stat rejects " + bad);
        }

        long now = 1798000000000L;
        ShellSyntax.Item listed = ShellSyntax.parse(
                "-rwxr-x---    1 0        0                4 Dec 29 01:52 ./-d x", false, now);
        check(listed.regular && listed.entry.name.equals("-d x") && listed.entry.size == 4
                && listed.entry.permissions == 0750 && listed.entry.modified > 0, "ls file");
        ShellSyntax.Item link = ShellSyntax.parse(
                "lrwxrwxrwx    1 0        0                8 Jan  2  2020 ./broken -> /nowhere", false, now);
        check(link.entry.link && link.entry.name.equals("broken") && link.entry.modified == 1577923200000L, "ls link");
        check(ShellSyntax.parse("lrwxrwxrwx 1 0 0 8 Jan  2  2020 ./a -> b -> /c", false, now) == null,
                "ambiguous link rejected");
        check(ShellSyntax.parse("crw-rw-rw- 1 0 0 1,   3 Jan  2  2020 ./null", false, now).entry.name.equals("null"),
                "ls device");
        check(ShellSyntax.parse("drwxr-xr-x 2 0 0 40 Jan  2  2020 /a b ./c", false, now).entry.name
                .equals("/a b ./c"), "ls single path");
        check(ShellSyntax.parse("total 4", false, now) == null, "ls rejects noise");
        check(ShellSyntax.permissions("-rwsr-sr-t") == 07755, "special bits");
        System.out.println("Shell syntax checks passed");
    }

    private static void refused(Runnable action, String label) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(label);
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }
}
