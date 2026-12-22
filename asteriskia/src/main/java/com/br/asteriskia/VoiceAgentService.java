package com.br.asteriskia;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.audio.transcription.AudioTranscriptionPrompt;
import org.springframework.ai.audio.transcription.TranscriptionModel;
import org.springframework.ai.audio.tts.TextToSpeechModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class VoiceAgentService {

    private static final Logger log = LoggerFactory.getLogger(VoiceAgentService.class);

    private final ChatClient chatClient;
    private final TranscriptionModel transcriptionModel;
    private final TextToSpeechModel speechModel;
    private final Map<String, List<Message>> conversationHistory = new ConcurrentHashMap<>();

    public VoiceAgentService(
            @Qualifier("ollamaChatModel") ChatModel chatModel,
            TranscriptionModel transcriptionModel,
            TextToSpeechModel speechModel,
            TelephonyTools telephonyTools) {

        this.transcriptionModel = transcriptionModel;
        this.speechModel = speechModel;

        this.chatClient = ChatClient.builder(chatModel)
                .defaultSystem("""
                    Você é um atendente virtual de telefonia.
                    Responda de forma objetiva, natural e em no máximo duas frases curtas.
                    Não use listas, markdown ou emojis, pois sua resposta será lida em voz alta.
                    """)
                .defaultTools(telephonyTools)
                .build();
    }

    public byte[] processTurn(String callId, Resource userAudioWav) {
        log.info("[Call {}] 1. Enviando áudio ao Whisper (STT)...", callId);
        AudioTranscriptionPrompt prompt = new AudioTranscriptionPrompt(userAudioWav);
        String userText = transcriptionModel.call(prompt).getResult().getOutput();
        log.info("[Call {}] 2. Whisper transcreveu: '{}'", callId, userText);

        if (userText == null || userText.isBlank() ||  userText.replaceAll("[^\\p{L}\\p{N}]", "").isEmpty()) {
            log.info("[Call {}] Transcrição vazia ou apenas ruído ignorada.", callId);
            return new byte[0];
        }

        List<Message> history = conversationHistory.computeIfAbsent(callId, k -> new ArrayList<>());
        history.add(new UserMessage(userText));

        log.info("[Call {}] 3. Consultando Ollama (Llama)...", callId);
        String aiResponse = chatClient.prompt()
                .messages(history)
                .call()
                .content();
        log.info("[Call {}] 4. Llama respondeu: '{}'", callId, aiResponse);

        if (aiResponse == null || aiResponse.isBlank()) {
            return new byte[0];
        }

        history.add(new AssistantMessage(aiResponse));

        log.info("[Call {}] 5. Sintetizando voz no Piper (TTS)...", callId);
        byte[] audioOut = speechModel.call(aiResponse);
        log.info("[Call {}] 6. Piper gerou {} bytes", callId, audioOut != null ? audioOut.length : 0);
        return audioOut;
    }
}