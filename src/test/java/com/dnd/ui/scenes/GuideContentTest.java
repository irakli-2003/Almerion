package com.dnd.ui.scenes;

import com.dnd.ui.i18n.TranslationService;
import org.junit.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;

public class GuideContentTest {
    @Test public void guideIsFullyTranslatedIntoGeorgian() {
        TranslationService georgian = TranslationService.createDefault();
        georgian.setLanguage("ka");
        assertEquals(List.of(), GuideContent.TOPICS.stream()
            .flatMap(t -> Stream.concat(Stream.of(t.title()), t.paragraphs().stream()))
            .filter(t -> t.equals(georgian.lookup(t))).toList());
    }
}