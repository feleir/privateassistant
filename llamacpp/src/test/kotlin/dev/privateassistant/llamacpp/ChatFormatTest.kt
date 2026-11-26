package dev.privateassistant.llamacpp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChatFormatTest {
    @Test
    fun qwen3WithThinkingOffMatchesLlamaServer() {
        // llama-server b12756, Qwen3-0.6B, /apply-template with enable_thinking false.
        val f = ChatFormat.detect("{%- if enable_thinking is defined %}<|im_start|>{{ role }}")!!
        assertEquals(ChatFormat.CHATML_NO_THINK, f)
        assertEquals(
            "<|im_start|>system\nSYS<|im_end|>\n<|im_start|>user\nUSR<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
            f.prefix("SYS") + "USR" + f.userClose,
        )
        assertEquals("<|im_start|>user\nUSR<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n", f.prefix("") + "USR" + f.userClose)
    }

    @Test
    fun plainChatMlAndGemma() {
        assertEquals(ChatFormat.CHATML, ChatFormat.detect("{{ bos_token }}<|im_start|>{{ message['role'] }}"))
        val g = ChatFormat.detect("{{ bos_token }}<start_of_turn>user")!!
        assertEquals(ChatFormat.GEMMA, g)
        assertEquals("<start_of_turn>user\nSYS\n\nUSR<end_of_turn>\n<start_of_turn>model\n", g.prefix("SYS") + "USR" + g.userClose)
        assertNull(ChatFormat.detect("<|start_of_role|>system"))
        assertNull(ChatFormat.detect(null))
    }
}
