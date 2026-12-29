package com.clarice.wakevoice;

import java.util.Map;
import static com.clarice.wakevoice.VoiceOrder.*;

/**
 * Local-only personal vocabulary for nicknames, app aliases, pronunciations and command shortcuts.
 * Never rewrites message bodies or search queries globally. Never synced to GitHub.
 */
public final class PersonalVocab {
    public static final String PREFIX_APP = "app:";
    public static final String PREFIX_CMD = "cmd:";

    private PersonalVocab() {}

    public static String normalizeKey(String raw) {
        return key(raw).replaceFirst("[.!?]+$", "").trim();
    }

    public static String resolveAppAlias(Map<String, ?> vocab, String spokenApp) {
        if (vocab == null || spokenApp == null) return spokenApp;
        String norm = normalizeKey(spokenApp);
        for (String candidate : new String[]{norm, "meu " + norm, "minha " + norm, norm.replaceFirst("^(?:meu|minha)\\s+", "")}) {
            Object v = vocab.get(PREFIX_APP + candidate);
            if (v instanceof String && !((String) v).trim().isEmpty()) {
                return ((String) v).trim();
            }
        }
        return spokenApp;
    }

    public static String resolveCommandAlias(Map<String, ?> vocab, String spokenCmd) {
        if (vocab == null || spokenCmd == null) return spokenCmd;
        String norm = normalizeKey(spokenCmd);
        Object v = vocab.get(PREFIX_CMD + norm);
        return v instanceof String && !((String) v).trim().isEmpty() ? ((String) v).trim() : spokenCmd;
    }

    public static VoiceOrder applyVocab(Map<String, ?> names, Map<String, ?> vocab, VoiceOrder order, boolean expectingName) {
        VoiceOrder out = SpeechNames.apply(names, order, expectingName);
        if (out == null) return null;
        if (out.op == Op.LAUNCH && !out.text.isEmpty()) {
            String alias = resolveAppAlias(vocab, out.text);
            if (!alias.equals(out.text)) {
                out = out.withText(alias);
            }
        }
        if (out.next != null) {
            out = out.withNext(applyVocab(names, vocab, out.next, false));
        }
        return out;
    }
}
