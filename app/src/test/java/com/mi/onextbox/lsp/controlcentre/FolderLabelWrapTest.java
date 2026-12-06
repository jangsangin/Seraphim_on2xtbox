package com.mi.onextbox.lsp.controlcentre;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

public class FolderLabelWrapTest {
    /** Roughly a 14sp label: Hangul is wide, Latin narrower, a space narrow. */
    private static float width(String text) {
        float total = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            total += c == ' ' ? 4 : c < 0x80 ? 8 : 14;
        }
        return total;
    }

    private static String[] wrap(String label) {
        return FolderLabelWrap.lines(label, 71, FolderLabelWrapTest::width);
    }

    @Test public void shortNamesStayOnOneLine() {
        assertArrayEquals(new String[]{"기기 연결"}, wrap("기기 연결"));
        assertArrayEquals(new String[]{"화면 공유"}, wrap("화면 공유"));
        assertArrayEquals(new String[]{"손전등"}, wrap("손전등"));
    }

    @Test public void fourCharactersNeverWrapEvenWhenTight() {
        assertArrayEquals(new String[]{"가나다라"}, FolderLabelWrap.lines("가나다라", 40, FolderLabelWrapTest::width));
    }

    @Test public void longWordWithoutSpacesSplitsNearTheMiddle() {
        assertArrayEquals(new String[]{"스크린", "캐스트"}, wrap("스크린캐스트"));
    }

    @Test public void longNamesBreakAtSpaces() {
        assertArrayEquals(new String[]{"텍스트", "음성 변환"}, wrap("텍스트 음성 변환"));
        assertArrayEquals(new String[]{"Windows와", "연결"}, FolderLabelWrap.lines("Windows와 연결", 75,
                FolderLabelWrapTest::width));
    }

    @Test public void latinWordFollowedByParticleCutsAtTheScriptChange() {
        assertArrayEquals(new String[]{"Windows", "와 연결"}, FolderLabelWrap.lines("Windows와 연결", 60,
                FolderLabelWrapTest::width));
    }

    @Test public void emptyNamesHaveNoLines() {
        assertArrayEquals(new String[0], wrap("  "));
        assertArrayEquals(new String[0], wrap(null));
    }
}
