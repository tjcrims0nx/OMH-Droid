package com.openmind.harness;

import java.util.List;

/** Runs with the JDK only; no Android stubs or mocked native view. */
public final class NativeOpenUISelfTest {
    private static int passed;
    private static void check(boolean condition, String check) {
        if (!condition) throw new AssertionError(check);
        passed++;
    }
    public static void main(String[] args) {
        List<NativeOpenUI.Block> view = NativeOpenUI.read("root = Stack([heading, card])\n"
                + "heading = TextContent(\"Progress\", \"large-heavy\")\n"
                + "card = Card([CardHeader(\"Milestone\", \"December\"), "
                + "Table([Col(\"Task\", [\"Build\", \"Run\"]), Col(\"Status\", [\"Passed\", \"Waiting\"])])])");
        check(view != null && view.size() == 4, "canonical forward references and stack/card");
        check(((NativeOpenUI.Line) view.get(0)).style == NativeOpenUI.Style.HEADING, "native heading style");
        check(((NativeOpenUI.Line) view.get(2)).style == NativeOpenUI.Style.CAPTION, "native caption style");
        NativeOpenUI.Table table = (NativeOpenUI.Table) view.get(3);
        check(table.headers.toString().equals("[Task, Status]"), "ordered table heading");
        check(table.rows.toString().equals("[[Build, Passed], [Run, Waiting]]"), "column-major canonical rows");
        view = NativeOpenUI.read("```openui-lang\nroot=Stack([TextContent(\"Hi \\uD83D\\uDE80\\nPlanet\")])\n```");
        check(view != null && ((NativeOpenUI.Line) view.get(0)).text.equals("Hi 🚀\nPlanet"), "strict JSON escape / unicode handling");
        for (String invalid : new String[]{
                "plain prose", "```javascript\nroot=Stack([TextContent(\"No\")])\n```",
                "root = Stack([Button(\"Run\")])", "root = Stack([@action(\"exec\")])",
                "root=Stack([item])\nitem=Card([root])", "root=Stack([TextContent(\"x\")])\nitem=TextContent(\"unused\")",
                "root=Stack([TextContent(\"x\")])\nroot=Card([TextContent(\"y\")])",
                "root=Stack([TextContent(\"bad\\uD800\")])",
                "root=Stack([Table([Col(\"one\",[\"x\"]),Col(\"two\",[])])])",
                "root=Stack([TextContent(\"broken\")]", "root=Stack([TextContent(\"x\", \"invalid style\")])",
                "root=Stack([TextContent(\"x\")])\nignored()", "root=Stack([TextContent(\"x\")]) trailing prose",
                "root=Card([Table([Col(\"x\",[]) , TextContent(\"not a column\")])])",
        }) check(NativeOpenUI.read(invalid) == null, "unsupported/malformed input rejected: " + invalid);
        String huge = "root = Stack([TextContent(\"" + new String(new char[20000]).replace('\u0000', 'x') + "\")])";
        check(NativeOpenUI.read(huge) == null, "oversized program rejected");
        System.out.println("NativeOpenUI: " + passed + "/" + passed + " cases passed");
    }
}
