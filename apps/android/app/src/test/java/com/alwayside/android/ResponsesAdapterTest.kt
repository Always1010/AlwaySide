package com.alwayside.android

import org.junit.Assert.*
import org.junit.Test

class ResponsesAdapterTest {
    @Test fun responsesKeepSystemTextImageAndHistoryFormat() {
        val request = ResponsesAdapter.request(AppConfig(), listOf(ChatMessage("assistant", "old")), "question", "data:image/png;base64,AAAA")
        assertEquals("responses", request.route)
        assertEquals(false, request.body["store"])
        assertEquals("input_image", request.body.items("input").last().wireObject().items("content").last().wireObject().text("type"))
    }
    @Test fun screenshotPartsStayInReadingOrderForEveryProtocol() {
        val parts = listOf("data:image/jpeg;base64,AQID", "data:image/jpeg;base64,BAUG")
        val config = AppConfig(reasoning = "")
        val responses = ResponsesAdapter.request(config, emptyList(), "question", parts)
        assertEquals(parts, responses.body.items("input").last().wireObject().items("content").drop(1)
            .map { it.wireObject().text("image_url") })

        val chat = ChatCompletionsAdapter.request(config.copy(apiProtocol = ApiProtocol.CHAT_COMPLETIONS),
            emptyList(), "question", parts)
        assertEquals(parts, chat.body.items("messages").last().wireObject().items("content").drop(1)
            .map { it.wireObject().obj("image_url").text("url") })

        val gemini = GeminiAdapter.request(config.copy(providerKind = ProviderKind.GEMINI, apiProtocol = ApiProtocol.GEMINI,
            model = "gemini-2.5-flash"), emptyList(), "question", parts)
        val encoded = parts.map { it.substringAfter(',') }
        assertEquals(encoded, gemini.body.items("contents").last().wireObject().items("parts").drop(1)
            .map { it.wireObject().obj("inlineData").text("data") })

        val claude = ClaudeMessagesAdapter().request(config.copy(providerKind = ProviderKind.CLAUDE,
            apiProtocol = ApiProtocol.CLAUDE, model = "claude-sonnet-4-6"), emptyList(), "question", parts)
        assertEquals(encoded, claude.body.items("messages").last().wireObject().items("content").dropLast(1)
            .map { it.wireObject().obj("source").text("data") })
    }
    @Test fun responseMustConfirmCompletionAndMatchAccumulatedText() {
        val decoder = ResponsesAdapter.decoder(AppConfig()); val chunks = StringBuilder()
        decoder.accept("", mapOf("type" to "response.output_text.delta", "delta" to "hello")) { chunks.append(it) }
        assertThrows(ProviderException::class.java) { decoder.finish {} }
        decoder.accept("", mapOf("type" to "response.completed", "response" to mapOf("status" to "completed",
            "output" to listOf(mapOf("type" to "message", "content" to listOf(mapOf("type" to "output_text", "text" to "hello"))))))) {}
        assertEquals("hello", decoder.finish {}); assertEquals("hello", chunks.toString())
    }
    @Test fun failureAndUnsupportedDeepseekCapabilitiesCannotLookSuccessful() {
        assertThrows(ProviderException::class.java) { ResponsesAdapter.decoder(AppConfig()).accept("response.incomplete", emptyMap()) {} }
        assertThrows(ProviderException::class.java) { ResponsesAdapter.decoder(AppConfig()).accept("__DONE__", emptyMap()) {} }
        assertThrows(ProviderException::class.java) { ProviderCapabilities.validate(AppConfig(providerKind = ProviderKind.DEEPSEEK, model = "deepseek-v4-pro"), true) }
        assertFalse(ProviderCapabilities.search(AppConfig(providerKind = ProviderKind.DEEPSEEK, model = "deepseek-flash")))
    }
    @Test fun completedWithoutFinalTextCannotValidatePartialDeltas() {
        val decoder = ResponsesAdapter.decoder(AppConfig())
        decoder.accept("response.output_text.delta", mapOf("delta" to "partial")) {}
        assertThrows(ProviderException::class.java) {
            decoder.accept("response.completed", mapOf("response" to mapOf("status" to "completed", "output" to emptyList<Any>()))) {}
        }
        assertFalse(decoder.complete)
    }
}
