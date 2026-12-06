package com.mi.onextbox.lsp.controlcentre;

import java.text.BreakIterator;

/**
 * Splits a tile name into at most two lines for the narrow tiles of a wide folder.
 *
 * <p>Short names (four characters or fewer, or anything that fits) stay on one line. Longer
 * names break at a space, keeping as many words on the first line as fit. A single word too
 * long for one line ("스크린캐스트") is cut near its middle ("스크린" / "캐스트"), preferring the
 * point where Latin text meets Hangul ("Windows" / "와"). The second line is ellipsized by the
 * caller when it is still too long.
 */
final class FolderLabelWrap {
    static final int SINGLE_LINE_MAX_CHARACTERS = 4;

    interface Measure {
        float width(String text);
    }

    private FolderLabelWrap() {}

    static String[] lines(String label, float maxWidth, Measure measure) {
        if (label == null) return new String[0];
        String name = label.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) return new String[0];
        if (characters(name) <= SINGLE_LINE_MAX_CHARACTERS || measure.width(name) <= maxWidth) {
            return new String[]{name};
        }
        int best = -1;
        for (int space = name.indexOf(' '); space > 0; space = name.indexOf(' ', space + 1)) {
            if (measure.width(name.substring(0, space)) > maxWidth) break;
            best = space;
        }
        if (best > 0) return new String[]{name.substring(0, best), name.substring(best + 1)};
        int wordEnd = name.indexOf(' ');
        String word = wordEnd < 0 ? name : name.substring(0, wordEnd);
        int cut = wordCut(word, maxWidth, measure);
        if (cut <= 0 || cut >= name.length()) return new String[]{name};
        return new String[]{name.substring(0, cut), name.substring(cut).trim()};
    }

    /** Where to cut a word that does not fit on one line; 0 when it cannot be cut. */
    private static int wordCut(String word, float maxWidth, Measure measure) {
        BreakIterator graphemes = BreakIterator.getCharacterInstance();
        graphemes.setText(word);
        float half = measure.width(word) / 2;
        int fitting = 0, balanced = 0, script = 0;
        graphemes.first();
        for (int end = graphemes.next(); end != BreakIterator.DONE && end < word.length(); end = graphemes.next()) {
            if (measure.width(word.substring(0, end)) > maxWidth) break;
            fitting = end;
            if (balanced == 0 && measure.width(word.substring(0, end)) >= half) balanced = end;
            if (isLatin(word.codePointBefore(end)) && isHangul(word.codePointAt(end))) script = end;
        }
        if (script > 0) return script;
        if (balanced > 0) return balanced;
        return fitting;
    }

    private static int characters(String text) {
        BreakIterator graphemes = BreakIterator.getCharacterInstance();
        graphemes.setText(text);
        int count = 0;
        while (graphemes.next() != BreakIterator.DONE) count++;
        return count;
    }

    private static boolean isLatin(int codePoint) {
        return Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN
                || Character.isDigit(codePoint);
    }

    private static boolean isHangul(int codePoint) {
        return Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HANGUL;
    }
}
