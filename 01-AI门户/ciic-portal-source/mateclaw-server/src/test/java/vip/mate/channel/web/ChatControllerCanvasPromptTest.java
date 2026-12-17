package vip.mate.channel.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatControllerCanvasPromptTest {

    @Test
    void keepsExistingDocumentAndEditInstructionInPrompt() {
        String prompt = ChatController.applyCanvasInstruction(
                "把第二点改成支持 PDF",
                true,
                "# 产品需求\n\n- 支持 Word\n- 支持图片");

        assertTrue(prompt.contains("# 产品需求"));
        assertTrue(prompt.contains("- 支持 Word"));
        assertTrue(prompt.contains("把第二点改成支持 PDF"));
        assertTrue(prompt.contains("Preserve every section"));
    }

    @Test
    void leavesNormalChatPromptUntouched() {
        assertEquals("普通问题", ChatController.applyCanvasInstruction("普通问题", false, "# 文档"));
    }
}
