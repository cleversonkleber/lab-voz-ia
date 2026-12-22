package com.br.asteriskia;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

@Component
public class AsteriskAriClient {

    private static final Logger log = LoggerFactory.getLogger(AsteriskAriClient.class);
    private final WebClient webClient;

    public AsteriskAriClient(
            WebClient.Builder webClientBuilder,
            @Value("${asterisk.ari.url:http://localhost:8088/ari}") String ariUrl,
            @Value("${asterisk.ari.user:asterisk}") String ariUser,
            @Value("${asterisk.ari.password:asterisk}") String ariPassword) {

        this.webClient = webClientBuilder
                .baseUrl(ariUrl)
                .defaultHeaders(headers -> headers.setBasicAuth(ariUser, ariPassword))
                .build();
    }

    public void redirectChannelToQueue(String callId, String fila, String resumo) {
        log.info("[ARI] Solicitando transbordo | CallID: {} | Fila: {} | Resumo: {}", callId, fila, resumo);

        webClient.post()
                .uri(uriBuilder -> uriBuilder
                        .path("/channels/{channelId}/redirect")
                        .queryParam("endpoint", "PJSIP/1002")
                        .build(callId))
                .retrieve()
                .toBodilessEntity()
                .doOnSuccess(res -> log.info("[ARI] Canal {} redirecionado com sucesso", callId))
                .doOnError(err -> log.warn("[ARI] Falha ao chamar ARI: {}", err.getMessage()))
                .subscribe();
    }
}