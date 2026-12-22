package com.br.asteriskia.audio;

import com.br.asteriskia.VoiceAgentService;
import io.netty.buffer.ByteBuf;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.netty.DisposableServer;
import reactor.netty.tcp.TcpServer;
import io.netty.buffer.Unpooled;


@Component
public class AudioSocketServer {

    private static final Logger log = LoggerFactory.getLogger(AudioSocketServer.class);
    

    @Value("${asterisk.audiosocket.port:9092}")
    private int port;

    private final VoiceAgentService voiceAgentService;
    private DisposableServer server;

    public AudioSocketServer(VoiceAgentService voiceAgentService) {
        this.voiceAgentService = voiceAgentService;
    }

    @PostConstruct
    public void start() {
        this.server = TcpServer.create()
                .port(port)
                .handle((inbound, outbound) -> {
                    AudioSocketSession session = new AudioSocketSession(voiceAgentService, outbound);
                    ByteBuf accumulator = Unpooled.buffer();

                    return inbound.receive()
                            .doOnNext(buf -> {
                                accumulator.writeBytes(buf);
                                parseFrames(accumulator, session);
                            })
                            .doFinally(signal -> {
                                accumulator.release();
                                log.info("Conexão AudioSocket encerrada ({})", signal);
                            })
                            .then();
                })
                .bindNow();

        log.info("Servidor AudioSocket (Reactor Netty) escutando na porta TCP {}", port);
    }

    private void parseFrames(ByteBuf buffer, AudioSocketSession session) {
        while (buffer.readableBytes() >= 3) {
            buffer.markReaderIndex();
            byte type = buffer.readByte();
            int payloadLength = buffer.readUnsignedShort();

            if (buffer.readableBytes() < payloadLength) {
                buffer.resetReaderIndex();
                break;
            }

            byte[] payload = new byte[payloadLength];
            buffer.readBytes(payload);

            switch (type) {
                case 0x01 -> session.setCallUuid(payload);
                case 0x10 -> session.onAudioFrame(payload);
                case 0x00 -> log.info("Asterisk sinalizou desligamento (Hangup)");
                default -> log.debug("Frame AudioSocket ignorado: tipo=0x{}", Integer.toHexString(type));
            }
        }
        buffer.discardReadBytes();
    }

    @PreDestroy
    public void stop() {
        if (server != null && !server.isDisposed()) {
            server.disposeNow();
        }
    }
}