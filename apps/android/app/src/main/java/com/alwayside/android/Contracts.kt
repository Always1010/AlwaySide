package com.alwayside.android

internal data class AppConfig(
    val apiKey: String = "",
    val baseUrl: String = "https://api.openai.com/v1",
    val model: String = "gpt-6-luna",
    val transcriptionModel: String = "gpt-transcribe",
    val instructions: String = "你是 AlwaySide 悬浮助手，帮助用户翻译、理解内容和解答问题。首次回答时，第一行请使用标题总结概括用户要翻译或解释的图片或文字内容，不需要强调本次任务是图片还是文字。",
    val defaultQuestion: String = "根据情境概括一下大意。如果图片中存在英文句子，请以中英对照的形式翻译成中文，中英对照应换行而非分列(不要出现竖线|)；并列出其中可能包含的难点词汇或短语。",
    val audioQuestion: String = "结合语境概括大意。如果是英文的话，请将这段文字以中英对照的形式翻译成中文，中英对照应换行而非分列(不要出现竖线|)；并列出其中可能包含的难点词汇或短语。",
    val autoUpdateImage: Boolean = false,
    val maxOutputTokens: Int = 8192,
    val reasoning: String = "none",
    val webSearch: Boolean = false,
    val verbosity: String = "",
    val temperature: Double? = null,
    val topP: Double? = null,
    val transcriptionPrompt: String = "保留原语言和自然标点，按完整语意分段；能明确区分说话人时分行，不确定时不要强行划分。",
    val audioOutput: String = "interpret",
    val textQuestion: String = "请将选中的文字翻译成中文，并按需要解释语境。",
    val providerKind: ProviderKind = ProviderKind.CUSTOM,
    val apiProtocol: ApiProtocol = ApiProtocol.RESPONSES,
    val apiVersion: String = "2026-10-21",
    val workspaceId: String = "",
    val connectionId: String = "legacy",
    val connectionName: String = "原有连接",
    val connections: List<ConnectionProfile> = emptyList(),
    val transcriptionConnectionId: String? = "legacy",
    val credentialRevision: Long = 0,
    val continuationMessages: List<Map<String, Any?>> = emptyList(),
    val serviceCatalog: ServiceCatalog? = null,
    val credentialId: String = "",
    val endpointId: String = "",
    val transcriptionLanguage: String = "",
) {
    override fun toString() = "AppConfig(credentials redacted)"
}

internal data class ChatMessage(val role: String, val text: String, val evidence: String = "", val searchSuggestions: String = "")
internal data class StoredConversation(
    val id: String,
    val updatedAt: Long,
    val title: String,
    val messages: List<ChatMessage>,
    val evidence: String,
    val transcript: String = "",
    val kind: String = "text",
    val status: String = "已完成",
    val sourceText: String = "",
    val favoriteAt: Long = 0,
    val historyEnteredAt: Long = 0,
    val tags: List<String> = emptyList(),
    val customTitle: String = "",
    val lastCompletedAt: Long? = null,
) {
    val isFavorite: Boolean get() = favoriteAt > 0
    val completionTime: Long get() = lastCompletedAt
        ?: if (messages.any { it.role == "assistant" }) updatedAt else 0L
}
