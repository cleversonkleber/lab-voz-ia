package com.br.asteriskia.audio;

import com.br.asteriskia.VoiceAgentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.NettyOutbound;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class AudioSocketSession {

    private static final Logger log = LoggerFactory.getLogger(AudioSocketSession.class);

    private static final double SILENCE_THRESHOLD = 450.0;
    private static final int SILENCE_CHUNKS_TRIGGER = 30; // 30 * 20ms = 600ms de silêncio
    private static final int MIN_SPEECH_BYTES = 16000;    // Ignora ruídos menores que 1.0s
    private static final int FRAME_BYTES = 320;           // 20ms em 8kHz 16-bit mono

    private static final byte[] SILENCE_PACKET = createPacket(new byte[FRAME_BYTES]);

    private String callId = UUID.randomUUID().toString();
    private final ByteArrayOutputStream speechBuffer = new ByteArrayOutputStream();
    private final AtomicBoolean isProcessing = new AtomicBoolean(false);
    private final ConcurrentLinkedQueue<byte[]> outboundQueue = new ConcurrentLinkedQueue<>();
    private boolean isSpeaking = false;
    private int silenceCounter = 0;

    private final ScheduledExecutorService vadTimer = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> endOfSpeechTask;

    private final VoiceAgentService voiceAgentService;
    private final NettyOutbound outbound;
    private final Disposable pacerSubscription;
    private int frameCounter = 0;
    private double maxRmsWindow = 0.0;

    public AudioSocketSession(VoiceAgentService voiceAgentService, NettyOutbound outbound) {
        this.voiceAgentService = voiceAgentService;
        this.outbound = outbound;

        // Envia 1 pacote a cada 20ms (voz da IA se houver na fila, ou silêncio para evitar timeout de 2000ms)
        this.pacerSubscription = Flux.interval(Duration.ofMillis(20))
                .flatMap(tick -> {
                    byte[] nextPacket = outboundQueue.poll();
                    return outbound.sendByteArray(Mono.just(nextPacket != null ? nextPacket : SILENCE_PACKET)).then();
                })
                .onErrorResume(err -> Mono.empty())
                .subscribe();
    }

    public void setCallUuid(byte[] uuidBytes) {
        ByteBuffer bb = ByteBuffer.wrap(uuidBytes);
        this.callId = new UUID(bb.getLong(), bb.getLong()).toString();
        log.info("[Call {}] Sessão AudioSocket iniciada", callId);
    }

    public synchronized void onAudioFrame(byte[] pcmFrame) {
        if (isProcessing.get() || !outboundQueue.isEmpty()) {
            return;
        }

        double rms = AudioUtils.calculateRms(pcmFrame);
        if (rms > SILENCE_THRESHOLD) {
            isSpeaking = true;
            silenceCounter = 0;
            speechBuffer.writeBytes(pcmFrame);

            // Watchdog: garante fechamento da fala em 750ms mesmo se o celular cortar pacotes no silêncio (DTX)
            if (endOfSpeechTask != null) {
                endOfSpeechTask.cancel(false);
            }
            endOfSpeechTask = vadTimer.schedule(this::flushSpeechFromTimer, 750, TimeUnit.MILLISECONDS);
        } else if (isSpeaking) {
            silenceCounter++;
            speechBuffer.writeBytes(pcmFrame);

            if (silenceCounter >= SILENCE_CHUNKS_TRIGGER) {
                if (endOfSpeechTask != null) {
                    endOfSpeechTask.cancel(false);
                }
                flushSpeechNow();
            }
        }

        if (rms > maxRmsWindow) {
            maxRmsWindow = rms;
        }
        if (++frameCounter % 50 == 0) {
            log.info("[Call {}] Pico RMS no último 1s: {}", callId, String.format("%.1f", maxRmsWindow));
            maxRmsWindow = 0.0;
        }
    }

    private synchronized void flushSpeechFromTimer() {
        if (isSpeaking && !isProcessing.get()) {
            flushSpeechNow();
        }
    }

    private void flushSpeechNow() {
        byte[] capturedPcm = speechBuffer.toByteArray();
        resetBuffer();

        if (capturedPcm.length >= MIN_SPEECH_BYTES) {
            processSpeechAsync(capturedPcm);
        }
    }

    private void processSpeechAsync(byte[] capturedPcm) {
        if (!isProcessing.compareAndSet(false, true)) {
            return;
        }
        log.info("[Call {}] Fala capturada ({} bytes). Enviando para Spring AI...", callId, capturedPcm.length);

        Mono.fromCallable(() -> {
            byte[] wavBytes = AudioUtils.wrapPcmAsWav(capturedPcm, 8000);
            Resource audioResource = new ByteArrayResource(wavBytes) {
                @Override
                public String getFilename() {
                    return "speech.wav";
                }
            };
            byte[] rawTtsPcm = voiceAgentService.processTurn(callId, audioResource);
            if (rawTtsPcm == null || rawTtsPcm.length == 0) {
                return new byte[0];
            }
            return AudioUtils.downsample22kTo8k(rawTtsPcm);
        })
        .subscribeOn(Schedulers.boundedElastic())
        .doOnSuccess(responsePcm8k -> {
            if (responsePcm8k != null && responsePcm8k.length > 0) {
                enqueueAudioForAsterisk(responsePcm8k);
            }
        })
        .doOnError(err -> log.error("[Call {}] Erro ao processar turno de voz", callId, err))
        .doFinally(signal -> isProcessing.set(false))
        .subscribe();
    }

    private void enqueueAudioForAsterisk(byte[] pcmData) {
        for (int offset = 0; offset < pcmData.length; offset += FRAME_BYTES) {
            int length = Math.min(FRAME_BYTES, pcmData.length - offset);
            byte[] chunk = new byte[FRAME_BYTES];
            System.arraycopy(pcmData, offset, chunk, 0, length);
            outboundQueue.offer(createPacket(chunk));
        }
        log.info("[Call {}] Resposta enfileirada para o Asterisk ({} bytes)", callId, pcmData.length);
    }

    private static byte[] createPacket(byte[] pcm320) {
        byte[] packet = new byte[3 + pcm320.length];
        packet[0] = 0x10;
        packet[1] = (byte) ((pcm320.length >> 8) & 0xFF);
        packet[2] = (byte) (pcm320.length & 0xFF);
        System.arraycopy(pcm320, 0, packet, 3, pcm320.length);
        return packet;
    }

    public void close() {
        if (endOfSpeechTask != null) {
            endOfSpeechTask.cancel(false);
        }
        vadTimer.shutdownNow();
        if (pacerSubscription != null && !pacerSubscription.isDisposed()) {
            pacerSubscription.dispose();
        }
    }

    private void resetBuffer() {
        speechBuffer.reset();
        isSpeaking = false;
        silenceCounter = 0;
    }
}