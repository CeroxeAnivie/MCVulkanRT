package top.ceroxe.mcvulkanrt.ui;

import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.internal.ui.pane.markup.Pml;
import top.ceroxe.mcvulkanrt.internal.ui.pane.markup.PmlException;
import top.ceroxe.mcvulkanrt.internal.ui.pane.markup.Pss;
import top.ceroxe.mcvulkanrt.internal.ui.pane.markup.PssException;

import static org.junit.jupiter.api.Assertions.*;

class UiThemeTest {
    @Test void stateVariantsDoNotLeakIntoOtherControls() {
        var styles = UiTheme.styles("""
                :root { --test-color: #abc123; --unit: 5; }
                .a.on, .b.on { fg: var(--test-color); padding: var(--unit); }
                .a.on { fg: #ffeecc; }
                .b:disabled { bg: #00000000; }
                """);
        assertEquals(0xffffeecc, styles.get(Pss.Selector.parse(".a.on")).fg);
        assertEquals(5, styles.get(Pss.Selector.parse(".a.on")).padding);
        assertEquals(0xffabc123, styles.get(Pss.Selector.parse(".b.on")).fg);
        assertEquals(0, styles.get(Pss.Selector.parse(".b:disabled")).bg);
    }

    @Test void rejectUnresolvedVariablesInvalidStylesAndExternalXmlEntities() {
        assertThrows(PssException.class, () -> UiTheme.styles(".a { fg: var(--missing); }"));
        assertThrows(PssException.class, () -> UiTheme.styles(".a { width: -1; }"));
        assertThrows(PssException.class, () -> UiTheme.styles(".a { width: 8;"));
        assertThrows(PmlException.class, () -> Pml.parse("<!DOCTYPE screen [<!ENTITY bad 'x'>]><screen>&bad;</screen>"));
    }
}
