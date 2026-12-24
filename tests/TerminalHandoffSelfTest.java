package com.openmind.harness;

import android.content.ComponentName;
import android.content.Intent;
import java.util.Collections;
import java.util.HexFormat;

public class TerminalHandoffSelfTest {
    private static int count;
    private static void check(boolean test, String note) { if(!test)throw new AssertionError(note); count++; }
    public static void main(String[] args) {
        check(TermuxHandoff.foregroundIntent(null)==null,"missing activity");
        check(TermuxHandoff.foregroundIntent(new ComponentName("com.example.other","Any"))==null,"wrong package");
        ComponentName target = new ComponentName("com.termux","com.termux.app.TermuxActivity");
        Intent i = TermuxHandoff.foregroundIntent(target);
        check(target.equals(i.getComponent()), "explicit component");
        check(Intent.ACTION_MAIN.equals(i.getAction()) && Collections.singleton(Intent.CATEGORY_LAUNCHER).equals(i.getCategories()), "foreground only");
        check(i.getData()==null && i.getType()==null && i.getClipData()==null && i.getExtras()==null && i.getSelector()==null, "empty payload");
        check(i.getFlags()==Intent.FLAG_ACTIVITY_NEW_TASK, "no grants");
        check(TermuxHandoff.trustedDigest(HexFormat.of().parseHex("228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42")), "F-Droid");
        check(TermuxHandoff.trustedDigest(HexFormat.of().parseHex("738f0a30a04d3c8a1be304af18d0779bcf3ea88fb60808f657a3521861c2ebf9")), "Play");
        check(!TermuxHandoff.trustedDigest(HexFormat.of().parseHex("b6da01480eefd5fbf2cd3771b8d1021ec791304bdd6c4bf41d3faabad48ee5e1")), "shared test key");
        check(!TermuxHandoff.trustedDigest(new byte[32]), "uncatalogued signer");
        System.out.println(count+"/10 terminal handoff contract checks passed (host; no installed app launched).");
    }
}
