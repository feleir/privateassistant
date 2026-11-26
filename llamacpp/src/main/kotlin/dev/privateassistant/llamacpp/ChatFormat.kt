package dev.privateassistant.llamacpp

/**
 * How a model's chat turns are written, split where the engine needs it: [prefix] is the fixed part (the
 * instructions and the opening of the user turn), processed once and saved; [userClose] follows the user's text
 * and opens the model's turn. The user's text itself is tokenized without special tokens, so it cannot open or
 * close a turn.
 *
 * Matches what llama-server's Jinja templates produce for these families with thinking off (checked against
 * `/apply-template` for Qwen3-0.6B, b12756). A BOS token, where the model wants one, comes from tokenizing the
 * prefix with special tokens added, not from the text.
 */
enum class ChatFormat {
    /** `<|im_start|>role\n…<|im_end|>\n`: Qwen2.5/3, LFM2/2.5, SmolLM2/3. */
    CHATML,

    /** CHATML whose template knows `enable_thinking` (Qwen3): an empty think block opens the reply. */
    CHATML_NO_THINK,

    /** `<start_of_turn>user\n…<end_of_turn>\n<start_of_turn>model\n`: Gemma 3 and FunctionGemma; no system turn. */
    GEMMA;

    fun prefix(system: String): String = when (this) {
        CHATML, CHATML_NO_THINK ->
            (if (system.isBlank()) "" else "<|im_start|>system\n${system.trim()}<|im_end|>\n") + "<|im_start|>user\n"
        GEMMA -> "<start_of_turn>user\n" + (if (system.isBlank()) "" else system.trim() + "\n\n")
    }

    val userClose: String
        get() = when (this) {
            CHATML -> "<|im_end|>\n<|im_start|>assistant\n"
            CHATML_NO_THINK -> "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
            GEMMA -> "<end_of_turn>\n<start_of_turn>model\n"
        }

    companion object {
        /** From the GGUF's chat template (`tokenizer.chat_template`); null when the family is not one of these. */
        fun detect(template: String?): ChatFormat? = when {
            template == null -> null
            "<|im_start|>" in template -> if ("enable_thinking" in template) CHATML_NO_THINK else CHATML
            "<start_of_turn>" in template -> GEMMA
            else -> null
        }
    }
}
