package com.example.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AppDatabase
import com.example.data.ChatRepository
import com.example.data.DocumentEntity
import com.example.data.MessageEntity
import com.example.api.GeminiService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.InputStream
import java.util.zip.ZipInputStream

class ChatViewModel(private val repository: ChatRepository) : ViewModel() {

    init {
        viewModelScope.launch {
            val existing = repository.getDocumentOneOff()
            if (existing == null) {
                repository.saveDocument(
                    com.example.data.DefaultKnowledge.FILE_NAME,
                    com.example.data.DefaultKnowledge.CONTENT
                )
            }
        }
    }

    private val _isUploading = MutableStateFlow(false)
    val isUploading: StateFlow<Boolean> = _isUploading.asStateFlow()

    private val _uploadError = MutableStateFlow<String?>(null)
    val uploadError: StateFlow<String?> = _uploadError.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText.asStateFlow()

    val allMessages: StateFlow<List<MessageEntity>> = repository.allMessages
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val activeDocument: StateFlow<DocumentEntity?> = repository.activeDocument
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    fun onInputTextChanged(text: String) {
        _inputText.value = text
    }

    fun uploadDocx(context: Context, uri: Uri) {
        _isUploading.value = true
        _uploadError.value = null
        
        viewModelScope.launch {
            try {
                val fileName = getFileName(context, uri)
                val inputStream = context.contentResolver.openInputStream(uri)
                if (inputStream == null) {
                    _uploadError.value = "Unable to open selected file."
                    _isUploading.value = false
                    return@launch
                }

                val extractedText = extractTextFromDocx(inputStream)
                if (extractedText.isBlank()) {
                    _uploadError.value = "File is empty or not a valid Word document (could not extract text content)."
                    _isUploading.value = false
                    return@launch
                }

                Log.d("ChatViewModel", "Extracted docx characters: ${extractedText.length}")
                
                // Save document content to Room Database
                repository.saveDocument(fileName, extractedText)
                
                // Clear chat history on new document import to keep QA accurate to the active source
                repository.clearMessages()
                
            } catch (e: Exception) {
                Log.e("ChatViewModel", "Failed to parse document", e)
                _uploadError.value = "Error parsing DOCX file: ${e.localizedMessage ?: e.message}"
            } finally {
                _isUploading.value = false
            }
        }
    }

    fun sendMessage() {
        val question = _inputText.value.trim()
        if (question.isEmpty() || _isGenerating.value) return

        _inputText.value = ""
        _isGenerating.value = true

        viewModelScope.launch {
            // Save user message to database
            repository.insertMessage("user", question)

            // Get active document
            val doc = repository.getDocumentOneOff()
            if (doc == null || doc.textContent.isBlank()) {
                repository.insertMessage("bot", "Please upload a DOCX document first to use as the source of truth.")
                _isGenerating.value = false
                return@launch
            }

            // Call Gemini Service
            val rawAnswer = GeminiService.answerQuestionFromDocument(
                documentText = doc.textContent,
                question = question
            )

            // Save bot response
            repository.insertMessage("bot", rawAnswer)
            _isGenerating.value = false
        }
    }

    fun clearChat() {
        viewModelScope.launch {
            repository.clearMessages()
        }
    }

    fun removeDocument() {
        viewModelScope.launch {
            repository.clearDocument()
            repository.clearMessages()
        }
    }

    private fun extractTextFromDocx(inputStream: InputStream): String {
        val zipInputStream = ZipInputStream(inputStream)
        var entry = zipInputStream.nextEntry
        val result = StringBuilder()
        
        try {
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val content = zipInputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    
                    // Regex matching standard paragraph text tags
                    val pRegex = Regex("(?s)<w:p\\b[^>]*>(.*?)</w:p>")
                    val tRegex = Regex("(?s)<w:t\\b[^>]*>(.*?)</w:t>")
                    
                    val paragraphs = pRegex.findAll(content)
                    for (pMatch in paragraphs) {
                        val pContent = pMatch.groupValues[1]
                        val tMatches = tRegex.findAll(pContent)
                        val pText = StringBuilder()
                        for (tMatch in tMatches) {
                            pText.append(tMatch.groupValues[1])
                        }
                        if (pText.isNotEmpty()) {
                            val decoded = decodeXmlEntities(pText.toString())
                            result.append(decoded).append("\n")
                        }
                    }
                    
                    // Fallback: If no paragraphs extracted, fetch any raw text elements (fallback robustness)
                    if (result.isEmpty()) {
                        val allTMatches = tRegex.findAll(content)
                        for (tMatch in allTMatches) {
                            val decoded = decodeXmlEntities(tMatch.groupValues[1])
                            result.append(decoded).append(" ")
                        }
                    }
                    break
                }
                entry = zipInputStream.nextEntry
            }
        } finally {
            zipInputStream.close()
        }
        return result.toString().trim()
    }

    private fun decodeXmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
    }

    private fun getFileName(context: Context, uri: Uri): String {
        var result: String? = null
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (index != -1) {
                        result = cursor.getString(index)
                    }
                }
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result?.lastIndexOf('/') ?: -1
            if (cut != -1) {
                result = result?.substring(cut + 1)
            }
        }
        return result ?: "document.docx"
    }
}

class ChatViewModelFactory(private val repository: ChatRepository) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ChatViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ChatViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
