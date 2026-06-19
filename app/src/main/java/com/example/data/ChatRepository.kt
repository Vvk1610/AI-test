package com.example.data

import kotlinx.coroutines.flow.Flow

class ChatRepository(private val database: AppDatabase) {
    val allMessages: Flow<List<MessageEntity>> = database.messageDao().getAllMessagesFlow()
    val activeDocument: Flow<DocumentEntity?> = database.documentDao().getDocumentFlow()

    suspend fun getDocumentOneOff(): DocumentEntity? {
        return database.documentDao().getDocumentOneOff()
    }

    suspend fun insertMessage(sender: String, text: String) {
        database.messageDao().insertMessage(MessageEntity(sender = sender, text = text))
    }

    suspend fun clearMessages() {
        database.messageDao().clearAllMessages()
    }

    suspend fun saveDocument(fileName: String, content: String) {
        database.documentDao().insertDocument(
            DocumentEntity(fileName = fileName, textContent = content)
        )
    }

    suspend fun clearDocument() {
        database.documentDao().deleteDocument()
    }
}
