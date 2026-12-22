package com.br.asteriskia.audio;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class AudioUtils {

    // Calcula a energia RMS (volume) de um frame PCM 16-bit Little-Endian
    public static double calculateRms(byte[] pcmData) {
        if (pcmData == null || pcmData.length < 2) return 0.0;
        long sum = 0;
        int samples = pcmData.length / 2;
        ByteBuffer buffer = ByteBuffer.wrap(pcmData).order(ByteOrder.LITTLE_ENDIAN);

        for (int i = 0; i < samples; i++) {
            short sample = buffer.getShort();
            sum += (long) sample * sample;
        }
        return Math.sqrt((double) sum / samples);
    }

    // Adiciona cabeçalho WAV (8kHz, 16-bit, Mono) ao PCM para envio ao Whisper
    public static byte[] wrapPcmAsWav(byte[] pcmData, int sampleRate) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int byteRate = sampleRate * 2;
        int dataSize = pcmData.length;
        int chunkSize = 36 + dataSize;

        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes());
        header.putInt(chunkSize);
        header.put("WAVE".getBytes());
        header.put("fmt ".getBytes());
        header.putInt(16);
        header.putShort((short) 1);
        header.putShort((short) 1);
        header.putInt(sampleRate);
        header.putInt(byteRate);
        header.putShort((short) 2);
        header.putShort((short) 16);
        header.put("data".getBytes());
        header.putInt(dataSize);

        out.write(header.array());
        out.write(pcmData);
        return out.toByteArray();
    }

    // Converte PCM 16-bit Mono de 22050Hz (padrão Piper) para 8000Hz (padrão Asterisk)
    public static byte[] downsample22kTo8k(byte[] inputPcm) {
        int inputSamples = inputPcm.length / 2;
        double ratio = 22050.0 / 8000.0;
        int outputSamples = (int) (inputSamples / ratio);

        ByteBuffer in = ByteBuffer.wrap(inputPcm).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.allocate(outputSamples * 2).order(ByteOrder.LITTLE_ENDIAN);

        for (int i = 0; i < outputSamples; i++) {
            int srcIndex = Math.min((int) (i * ratio), inputSamples - 1);
            out.putShort(in.getShort(srcIndex * 2));
        }
        return out.array();
    }
}